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

    @Test fun vendorAutoRestoresBeforeManualAndQuickActionsSelectTheirOwnRoute() {
        for (quick in listOf(false, true)) {
            val backend = Backend(listOf(first, second))
            backend.vendorAuto = true
            val session = PhoneNfcSession(backend)
            session.armLockCard(first.id)
            session.syncLockCard(true)
            if (quick) session.toggle(second.id) else session.change(second.id, false)
            session.syncLockCard(false)
            assertEquals(listOf("restore", "vendor:first", "change:null:false", "change:second:false"), backend.calls)
            assertEquals(second.id, backend.active)
            assertNull(session.lockCard())
        }
    }

    @Test fun failedOrUnverifiedVendorRestorePreventsManualActivation() {
        for (throws in listOf(false, true)) {
            val backend = Backend(listOf(first, second))
            backend.vendorAuto = true
            val session = PhoneNfcSession(backend)
            session.armLockCard(first.id)
            session.syncLockCard(true)
            backend.onStop = { backend.pending = true }
            backend.changeFails = throws
            assertThrows(Exception::class.java) { session.change(second.id, false) }
            assertEquals(listOf("restore", "vendor:first", "change:null:false"), backend.calls)
            assertTrue(backend.pending)
            assertNull(backend.active)
            assertNull(session.lockCard())
        }
    }

    @Test fun stopAutoAppliesOnlyToTheSessionThatPostedIt() {
        val backend = Backend(listOf(first, second))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        val old = session.autoSessionId()
        assertTrue(session.stopAuto(old))
        assertEquals(listOf("restore"), backend.calls)

        session.armLockCard(first.id)
        val current = session.autoSessionId()
        assertNotEquals(old, current)
        assertFalse(session.stopAuto(null))
        assertFalse(session.stopAuto(old))
        session.syncLockCard(true)
        assertEquals(first.id, backend.active)
        assertEquals(current, session.autoSessionId())
        assertTrue(session.stopAuto(current))
        assertNull(session.lockCard())
        assertNull(backend.active)

        session.armLockCard(first.id)
        val stale = session.autoSessionId()
        session.toggle(second.id)
        val calls = backend.calls.toList()
        assertFalse(session.stopAuto(stale))
        assertEquals(calls, backend.calls)
        assertEquals(second.id, backend.active)
    }

    @Test fun foregroundRetryWaitsForTheScreenAndRestoresOnlyOnce() {
        val backend = Backend(listOf(first)).apply { pending = true; needsUi = true }
        val session = PhoneNfcSession(backend)
        val failure = assertThrows(PhoneNfcSession.Failure::class.java) { session.retryRestore() }
        assertEquals(PhoneNfcSession.Reason.FOREGROUND_REQUIRED, failure.reason)
        assertTrue(backend.pending)
        assertTrue(backend.calls.isEmpty())
        backend.needsUi = false
        assertTrue(session.retryRestore())
        assertFalse(session.retryRestore())
        assertEquals(listOf("restore"), backend.calls)
    }

    @Test fun failedManualSwitchKeepsUnlockRestoreForThePreviousAutoCard() {
        for (quick in listOf(false, true)) {
            val backend = Backend(listOf(first, second))
            val session = PhoneNfcSession(backend)
            session.armLockCard(first.id)
            session.syncLockCard(true)
            backend.changeFails = true
            assertThrows(IllegalStateException::class.java) {
                if (quick) session.toggle(second.id) else session.change(second.id, false)
            }
            assertEquals(first.id, backend.active)
            backend.changeFails = false
            session.syncLockCard(false)
            assertNull(backend.active)
            assertEquals("change:null:false", backend.calls.last())
        }
    }

    @Test fun failedSwitchAfterRemovingAutoCardDoesNotRearmIt() {
        val backend = Backend(listOf(first, second))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        session.syncLockCard(true)
        backend.clearBeforeFailure = true
        backend.changeFails = true
        assertThrows(IllegalStateException::class.java) { session.change(second.id, false) }
        assertNull(session.lockCard())
        backend.changeFails = false
        session.syncLockCard(true)
        assertNull(backend.active)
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
        var clearBeforeFailure = false
        var vendorAuto = false
        override fun restoreBeforeManualSwitch() = vendorAuto
        var onStop: () -> Unit = {}
        var needsUi = false
        var consent = false
        var pending = false
        var retryId: String? = null
        override fun pendingUidRetryId() = retryId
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
            if (needsUi && card == null) PhoneNfcSession.Reason.FOREGROUND_REQUIRED
            else if (consent && card != null) PhoneNfcSession.Reason.CONSENT else null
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
            if (card == null) onStop()
            if (changeFails) {
                if (clearBeforeFailure) active = null
                throw IllegalStateException("NFC write failed")
            }
            if (consent && card != null && !confirmed) {
                throw PhoneNfcSession.Failure(PhoneNfcSession.Reason.CONSENT)
            }
            active = card?.id
        }
    }

    @Test fun notificationStopOnlyRestoresTheMatchingRetryAndNeverTogglesACard() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.pending = true
        backend.retryId = "current"
        assertFalse(session.stopUidRetry("expired"))
        assertEquals(first.id, backend.active)
        assertTrue(session.stopUidRetry("current"))
        assertNull(backend.active)
        backend.retryId = null
        assertFalse(session.stopUidRetry("current"))
        assertEquals(listOf("restore", "change:first:false", "change:null:false"), backend.calls)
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

    private class Clock(var duration: Int = 3) : PhoneAutoStop.Scheduler {
        var time = 20_000L
        var scheduled: PhoneAutoStop.Alarm? = null
        override fun elapsed() = time
        override fun seconds() = duration
        override fun saved() = scheduled
        override fun replace(previous: PhoneAutoStop.Alarm?, next: PhoneAutoStop.Alarm?) {
            assertEquals(scheduled, previous)
            scheduled = next
        }
    }

    @Test fun lockModeRetiresTheManualTimerAndIgnoresItsLateStop() {
        val backend = Backend(listOf(first, second))
        val clock = Clock()
        val session = PhoneNfcSession(backend, clock)
        session.toggle(first.id)
        val old = clock.scheduled!!
        session.armLockCard(second.id)
        assertNull(clock.scheduled)
        session.syncLockCard(true)
        assertNull(clock.scheduled)
        clock.time = old.atElapsed()
        assertFalse(session.stopIfDue(old.id()))
        assertFalse(session.stopTimed(old.id()))
        assertEquals(second.id, backend.active)
        session.syncLockCard(false)
        assertNull(backend.active)
        session.toggle(first.id)
        assertNull(session.lockCard())
        assertNotNull(clock.scheduled)
        session.syncLockCard(true)
        assertEquals(first.id, backend.active)
    }

    @Test fun failedLockCardRemovalPreservesRecoveryForEditsDeletesAndImports() {
        for (operation in listOf("save", "delete", "replace")) {
            val backend = Backend(listOf(first))
            val session = PhoneNfcSession(backend)
            session.armLockCard(first.id)
            session.syncLockCard(true)
            backend.pending = true
            backend.changeFails = true
            assertThrows(IllegalStateException::class.java) {
                when (operation) {
                    "save" -> session.beforeSave(first.id, byteArrayOf(4, 3, 2, 1))
                    "delete" -> session.beforeDelete(first.id)
                    else -> session.beforeReplace()
                }
            }
            assertNull(session.lockCard())
            assertNull(backend.active)
            assertTrue(backend.pending)
            assertEquals(NfcNotificationState.RECOVERY, NfcNotificationState.resolve(false, false,
                backend.activeId() != null, backend.recoveryPending()))
        }
    }

    @Test fun failedManualStopLeavesTheExistingSessionAndItsRetryAvailable() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.pending = true
        backend.changeFails = true
        backend.retryId = "manual"
        assertThrows(IllegalStateException::class.java) { session.change(null, false) }
        assertEquals(first.id, backend.active)
        assertFalse(session.retryRestore())
        backend.changeFails = false
        assertTrue(session.stopUidRetry("manual"))
        assertNull(backend.active)
    }

    @Test fun zeroOrAnEmptyFieldDisablesAutoStop() {
        for (value in listOf("", " ", "0", "00")) {
            assertEquals(0, PhoneAutoStop.parseSeconds(value))
        }
    }

    @Test fun durationRejectsInvalidOrOverflowingInputWithoutTruncating() {
        for (invalid in listOf("1.5", "-3", "+5", "-0", "100", "000", "005", "3600", "123456789012345", "1s")) {
            assertEquals(-1, PhoneAutoStop.parseSeconds(invalid))
        }
        assertEquals(1, PhoneAutoStop.parseSeconds("1"))
        assertEquals(5, PhoneAutoStop.parseSeconds("05"))
        assertEquals(99, PhoneAutoStop.parseSeconds(" 99 "))
    }

    @Test fun durationEditsRespectTheSourceSliceAndRetainedDigits() {
        assertTrue(PhoneAutoStop.acceptsDigits("x99y", 1, 3, 0))
        assertTrue(PhoneAutoStop.acceptsDigits("x99y", 1, 2, 1))
        assertTrue(PhoneAutoStop.acceptsDigits("", 0, 0, 1))
        assertFalse(PhoneAutoStop.acceptsDigits("1", 0, 1, 2))
        assertFalse(PhoneAutoStop.acceptsDigits("23", 0, 2, 1))
        assertFalse(PhoneAutoStop.acceptsDigits("4x", 0, 2, 0))
    }

    @Test fun maximumTimerArmsForNinetyNineSeconds() {
        val clock = Clock(99)
        val timer = PhoneAutoStop(clock)
        timer.activated()
        val alarm = clock.scheduled!!
        assertEquals(clock.time + 99_000L, alarm.atElapsed())
        clock.time = alarm.atElapsed() - 1
        assertFalse(timer.due(alarm.id()))
        clock.time++
        assertTrue(timer.due(alarm.id()))
    }

    @Test fun timerIsGlobalAndDoesNotChangeUntilTheNextSuccessfulActivation() {
        val backend = Backend(listOf(first, second))
        val clock = Clock(0)
        val session = PhoneNfcSession(backend, clock)
        session.toggle(first.id)
        assertNull(clock.scheduled)
        clock.duration = 3
        session.change(second.id, false)
        val initial = clock.scheduled!!
        assertEquals(23_000L, initial.atElapsed())
        clock.duration = 5
        session.initialize()
        assertSame(initial, clock.scheduled)
        session.toggle(null)
        assertNull(clock.scheduled)
        session.toggle(null)
        val tile = clock.scheduled!!
        assertEquals(25_000L, tile.atElapsed())
        clock.duration = 0
        clock.time = 24_999L
        assertFalse(session.stopIfDue(tile.id()))
        clock.time++
        backend.onStop = { assertSame(tile, session.autoStop.pending()) }
        assertTrue(session.stopIfDue(tile.id()))
        assertFalse(session.stopIfDue(tile.id()))
        assertNull(backend.active)
        assertNull(clock.scheduled)
        session.toggle(first.id)
        assertNull(clock.scheduled)
    }

    @Test fun staleTimeoutCannotStopAnotherCardOrAnotherActivationOfTheSameCard() {
        val backend = Backend(listOf(first, second))
        val clock = Clock()
        val session = PhoneNfcSession(backend, clock)
        session.toggle(first.id)
        val a = clock.scheduled!!
        session.toggle(second.id)
        val b = clock.scheduled!!
        session.toggle(first.id)
        val next = clock.scheduled!!
        val writes = backend.calls.size
        clock.time = next.atElapsed()
        assertFalse(session.stopIfDue(a.id()))
        assertFalse(session.stopIfDue(b.id()))
        assertEquals(writes, backend.calls.size)
        assertEquals(first.id, backend.active)
        assertTrue(session.stopIfDue(next.id()))
        assertEquals(writes + 1, backend.calls.size)
    }

    @Test fun earlyStopOnlyAppliesToTheActivationThatCreatedItsButton() {
        val backend = Backend(listOf(first))
        val clock = Clock()
        val session = PhoneNfcSession(backend, clock)
        session.toggle(first.id)
        val firstTimer = clock.scheduled!!
        assertTrue(session.stopTimed(firstTimer.id()))
        assertNull(clock.scheduled)
        session.toggle(first.id)
        val next = clock.scheduled!!
        assertFalse(session.stopTimed(firstTimer.id()))
        assertSame(next, clock.scheduled)
        assertEquals(first.id, backend.active)
        assertTrue(session.stopTimed(next.id()))
        assertFalse(session.stopTimed(next.id()))
        assertNull(backend.active)
    }

    @Test fun failedActivationDoesNotArmOrReplaceThePreviousTimer() {
        val backend = Backend(listOf(first, second)).apply { consent = true }
        val clock = Clock()
        val session = PhoneNfcSession(backend, clock)
        assertThrows(PhoneNfcSession.Failure::class.java) { session.toggle(first.id) }
        assertNull(clock.scheduled)
        session.change(first.id, true)
        val firstTimer = clock.scheduled!!
        assertThrows(PhoneNfcSession.Failure::class.java) { session.toggle(second.id) }
        assertEquals(firstTimer, clock.scheduled)
        clock.time = firstTimer.atElapsed()
        backend.changeFails = true
        backend.pending = true
        assertThrows(IllegalStateException::class.java) { session.stopIfDue(firstTimer.id()) }
        assertTrue(backend.pending)
        assertFalse(session.stopIfDue(firstTimer.id()))
    }

    @Test fun foregroundOnlyRestoreWaitsForAnAvailableScreen() {
        val backend = Backend(listOf(first))
        val clock = Clock()
        val session = PhoneNfcSession(backend, clock)
        session.toggle(first.id)
        val timer = clock.scheduled!!
        clock.time = timer.atElapsed()
        backend.needsUi = true
        assertFalse(session.stopIfDue(timer.id()))
        assertSame(timer, clock.scheduled)
        assertEquals(first.id, backend.active)
        backend.needsUi = false
        assertTrue(session.stopIfDue(timer.id()))
        assertNull(clock.scheduled)
        assertNull(backend.active)
    }

    @Test fun backupAfterProcessDeathOnlyRunsTheExistingStartupRecoveryOnce() {
        val clock = Clock()
        PhoneNfcSession(Backend(listOf(first)), clock).toggle(first.id)
        val alarm = clock.scheduled!!
        val backend = Backend(listOf(first)).apply { pending = true }
        val restarted = PhoneNfcSession(backend, clock)
        clock.time = alarm.atElapsed()
        assertFalse(restarted.stopIfDue("old"))
        assertTrue(backend.calls.isEmpty())
        assertTrue(restarted.stopIfDue(alarm.id()))
        assertFalse(restarted.stopIfDue(alarm.id()))
        assertEquals(listOf("restore"), backend.calls)
        assertNull(clock.scheduled)
    }

    @Test fun editingReplacingDeletingOrDisablingNfcRetiresTheRightAlarm() {
        val backend = Backend(listOf(first, second))
        val clock = Clock()
        val session = PhoneNfcSession(backend, clock)
        session.toggle(first.id)
        val alarm = clock.scheduled!!
        session.beforeDelete(second.id)
        session.beforeSave(first.id, first.uid)
        session.adapterOff(true, true)
        assertSame(alarm, clock.scheduled)
        session.beforeSave(first.id, byteArrayOf(1, 1, 1, 1))
        assertNull(clock.scheduled)
        session.toggle(second.id)
        session.beforeDelete(second.id)
        assertNull(clock.scheduled)
        session.toggle(first.id)
        session.beforeReplace()
        assertNull(clock.scheduled)
        session.toggle(first.id)
        session.adapterOff()
        assertNull(clock.scheduled)
    }
}
