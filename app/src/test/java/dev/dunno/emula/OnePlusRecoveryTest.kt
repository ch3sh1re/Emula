package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class OnePlusRecoveryTest {
    private val originalUid = byteArrayOf(0x72, 0x67, 0x18, 0x1A)
    private val fingerprint = "oneplus-recovery-test-firmware"

    private inner class Device : OnePlusVendorNfcController.Platform {
        val values = mutableMapOf<String, String?>(
            "hce_access_card_mode" to "1", "hce_access_card_atqa" to "0400",
            "hce_access_card_sak" to "28", "hce_access_card_uid" to "7267181A",
        )
        var saved: OnePlusVendorNfcController.Snapshot? = null
        var currentFirmware = fingerprint
        var config: MutableMap<Int, ByteArray> = mutableMapOf(
            0x30 to byteArrayOf(4), 0x31 to byteArrayOf(0),
            0x32 to byteArrayOf(0x28), 0x33 to originalUid.copyOf(),
        )
        var deny = false
        var reject: (() -> Unit)? = null
        var checks = 0
        var unavailableCheck = 0
        override fun checkIdleRejection() = reject != null
        override fun trialConfiguration(): Map<Int, ByteArray>? =
            if (++checks == unavailableCheck) null else config.mapValues { it.value.clone() }
        var readFails = false
        var clearFails = false
        var failGuardWrite = false
        var vendorCalls = 0
        var settingsWrites = 0
        var reads = 0
        var ignoreUid = false
        var afterDisable: ((Device) -> Unit)? = null
        var settle: ((Device) -> Unit)? = null
        override fun waitForController() { settle?.invoke(this) }
        val seenUids = mutableListOf<ByteArray>()
        override fun fingerprint() = currentFirmware
        override fun read(name: String) = values[name]
        override fun write(name: String, value: String?): Boolean {
            settingsWrites++
            if (failGuardWrite && name == "hce_access_card_mode" && value == "0") return false
            values[name] = value
            return true
        }
        override fun load() = saved
        override fun save(snapshot: OnePlusVendorNfcController.Snapshot) { saved = snapshot }
        override fun clear(): Boolean {
            if (clearFails) return false
            saved = null
            return true
        }
        override fun configuration(report: OemOperationReport): Map<Int, ByteArray> {
            reads++
            if (readFails) throw IllegalStateException("No GET response")
            return config
        }
        override fun invoke(enable: Boolean, atqa: ByteArray?, sak: ByteArray?, uid: ByteArray?): Boolean {
            vendorCalls++
            assertNotNull("Persist recovery before a vendor call", saved)
            if (deny) throw SecurityException("OplusNfcAdapterService requires com.oplus.permission.safe.NFC")
            reject?.let { it(); return false }
            if (enable) {
                seenUids.add(uid!!.copyOf())
                config[0x30] = byteArrayOf(atqa!![0])
                config[0x31] = byteArrayOf(atqa[1])
                config[0x32] = sak!!.copyOf()
                if (!ignoreUid) config[0x33] = uid.copyOf()
                values["hce_access_card_mode"] = "1"
            } else {
                assertNull(atqa)
                assertNull(sak)
                assertNull(uid)
                values["hce_access_card_mode"] = "0"
                for (field in listOf("atqa", "sak", "uid")) values["hce_access_card_$field"] = ""
                afterDisable?.invoke(this)
            }
            return true
        }
        fun retainOldMarker() {
            saved = OnePlusVendorNfcController.Snapshot("1", "0400", "28", "7267181A", fingerprint)
        }
    }

    private fun activate(device: Device, uid: ByteArray = byteArrayOf(1, 2, 3, 4)): OemOperationReport {
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE)
        OnePlusVendorNfcController.setCardEnabled(device, uid, true, report)
        return report
    }

    private fun restore(device: Device): OemOperationReport {
        val report = OemOperationReport(OemOperationReport.Operation.STARTUP_RESTORE)
        OnePlusVendorNfcController.setCardEnabled(device, ByteArray(4), false, report)
        return report
    }

    private fun Device.idle() {
        values["hce_access_card_mode"] = "0"
        config = mutableMapOf(0x30 to byteArrayOf(4), 0x31 to byteArrayOf(0),
            0x32 to byteArrayOf(0x20), 0x33 to byteArrayOf(8, 0, 0, 0),
            0x58 to byteArrayOf(0x74), 0x59 to byteArrayOf(), 0x85 to byteArrayOf(1))
    }

    private fun lock(device: Device) {
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE)
        OnePlusVendorNfcController.setCardEnabled(device, byteArrayOf(1, 2, 3, 4), true, report, true)
    }

    @Test fun lockRequiresCompleteIdleReadBeforeChangingController() {
        val device = Device().apply { idle(); config.remove(0x59) }
        assertThrows(IllegalStateException::class.java) { lock(device) }
        assertEquals(0, device.vendorCalls)
        assertNull(device.saved)
    }

    @Test fun lockRejectsEachNonIdleFieldEvenWhenOtherFieldsMatch() {
        for (id in listOf(0x30, 0x31, 0x32, 0x33, 0x58, 0x59, 0x85)) {
            val device = Device().apply {
                idle()
                config[id] = when (id) {
                    0x30 -> byteArrayOf(6)
                    0x31 -> byteArrayOf(12)
                    0x33 -> byteArrayOf(1, 2, 3, 4)
                    else -> byteArrayOf(0x7f)
                }
            }
            assertThrows(IllegalStateException::class.java) { lock(device) }
            assertNull(device.saved)
            assertEquals(0, device.vendorCalls)
            assertEquals(0, device.settingsWrites)
        }
    }

    @Test fun lockRequiresConsecutiveIdleReadsBeforeSaving() {
        val device = Device().apply { idle() }
        device.settle = {
            assertNull(it.saved)
            assertEquals(0, it.vendorCalls)
            if (it.reads == 1) it.config[0x30] = byteArrayOf(6) else it.idle()
        }
        lock(device)
        assertEquals(5, device.reads) // Four baseline samples, then activation confirmation.
        assertEquals(1, device.vendorCalls)
        assertEquals("04/00/20/08 00 00 00/74//01/", device.saved!!.autoBaseline)
    }

    @Test fun changingVendorModeDuringReadsPreventsSnapshot() {
        val device = Device().apply { idle() }
        device.settle = { it.values["hce_access_card_mode"] = "1" }
        assertThrows(IllegalStateException::class.java) { lock(device) }
        assertNull(device.saved)
        assertEquals(0, device.vendorCalls)
    }

    @Test fun delayedRestoreWaitsForTwoMatchingReadsWithoutRepeatingDisable() {
        val device = Device().apply { idle() }
        lock(device)
        assertEquals(3, device.reads)
        device.settle = { it.idle() }
        assertEquals("RESTORED_VERIFIED", restore(device).snapshotState)
        assertEquals(6, device.reads)
        assertEquals(2, device.vendorCalls)
        assertNull(device.saved)
    }

    @Test fun acceptedAutoActivationWithUnchangedUidRollsBack() {
        val device = Device().apply {
            idle()
            ignoreUid = true
            afterDisable = { it.idle() }
        }
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE)
        assertThrows(IllegalStateException::class.java) {
            OnePlusVendorNfcController.setCardEnabled(device, byteArrayOf(1, 2, 3, 4), true, report, true)
        }
        assertEquals(true, report.vendorCallSucceeded)
        assertEquals("VERIFY_LOCK_CARD_ACTIVATION", report.stage)
        assertEquals(true, report.rollbackSucceeded)
        assertNull(device.saved)
        assertEquals(2, device.vendorCalls)
    }

    @Test fun failedUidConfirmationKeepsRecoveryWhenRollbackAlsoFails() {
        val device = Device().apply { idle(); ignoreUid = true }
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE)
        assertThrows(IllegalStateException::class.java) {
            OnePlusVendorNfcController.setCardEnabled(device, byteArrayOf(1, 2, 3, 4), true, report, true)
        }
        assertEquals("VERIFY_LOCK_CARD_ACTIVATION", report.stage)
        assertEquals(false, report.rollbackSucceeded)
        assertNotNull(report.rollbackFailure)
        assertNotNull(device.saved)
        assertEquals(2, device.vendorCalls)
    }

    @Test fun rejectedAutoClearsOnlyAnUnchangedBaseline() {
        for (scenario in listOf("idle", "uid", "metadata", "missing", "other field", "unreadable", "clear failed")) {
            val device = Device().apply {
                idle()
                reject = {
                    when (scenario) {
                        "uid" -> config[0x33] = byteArrayOf(1, 2, 3, 4)
                        "metadata" -> values["hce_access_card_uid"] = "01020304"
                        "missing" -> config.remove(0x59)
                        "other field" -> config[0x58] = byteArrayOf(0)
                        "unreadable" -> unavailableCheck = 1
                        "clear failed" -> clearFails = true
                    }
                }
            }
            val failure = assertThrows(IllegalStateException::class.java) { lock(device) }
            assertFalse(failure is OnePlusVendorNfcController.UnchangedRejection)
            assertEquals(scenario, scenario != "idle", device.saved != null)
            assertEquals(1, device.vendorCalls)
            assertEquals(0, device.settingsWrites)
        }
    }

    @Test fun failedManualSwitchClearsAutoOnlyAfterVerifiedRollback() {
        for (accepted in listOf(false, true)) {
            val device = Device().apply { idle() }
            lock(device)
            val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE)
            if (accepted) {
                device.failGuardWrite = true
                device.afterDisable = { it.failGuardWrite = false; it.idle() }
            } else device.reject = {}
            CardSession.setActiveCardId("A")
            try {
                assertThrows(IllegalStateException::class.java) {
                    OnePlusVendorNfcController.setCardEnabled(device, byteArrayOf(5, 6, 7, 8), true, report)
                }
                PhoneNfcBackend.reconcileFailedOemChange(report)
                assertEquals(accepted, report.rollbackSucceeded == true)
                assertEquals(accepted, device.saved == null)
                assertEquals(!accepted, CardSession.isActive("A"))
            } finally {
                CardSession.clearActiveCard()
            }
        }
    }

    @Test fun delayedUidIsConfirmedWithoutRepeatingActivation() {
        val device = Device().apply { idle(); ignoreUid = true }
        device.settle = { if (it.vendorCalls == 1) it.config[0x33] = byteArrayOf(1, 2, 3, 4) }
        lock(device)
        assertEquals(1, device.vendorCalls)
        assertEquals(4, device.reads)
        assertEquals("06/0C/20/01 02 03 04/74//01/", device.saved!!.autoProfile)
    }

    @Test fun driftInAnyActiveFieldPreventsSecondDisable() {
        for (field in listOf(0x59, 0x58, 0x85, 0x30, 0x31, 0x32, 0x33)) {
            val device = Device().apply { idle() }
            lock(device)
            device.afterDisable = { it.config[field] = byteArrayOf(0x7f) }
            assertThrows(IllegalStateException::class.java) { restore(device) }
            assertEquals("field $field", 2, device.vendorCalls)
            assertNotNull(device.saved)
        }
    }

    @Test fun oldSnapshotWithoutVerifiedProfileCannotRetryDisable() {
        val device = Device().apply { idle() }
        lock(device)
        val saved = device.saved!!
        device.saved = OnePlusVendorNfcController.Snapshot(saved.mode, saved.atqa, saved.sak,
            saved.uid, saved.fingerprint, saved.autoBaseline, saved.autoUid)
        assertThrows(IllegalStateException::class.java) { restore(device) }
        assertEquals(2, device.vendorCalls)
        assertNotNull(device.saved)
    }

    @Test fun onlyConfirmedStalePassCanRetryDisableOnce() {
        val device = Device().apply { idle() }
        lock(device)
        device.afterDisable = { if (it.vendorCalls == 3) it.idle() }
        restore(device)
        assertEquals(3, device.vendorCalls)
        assertNull(device.saved)
    }

    @Test fun matchingUidAloneDoesNotClearRecoveryOrRepeatDisable() {
        val device = Device().apply { idle() }
        lock(device)
        device.afterDisable = { it.idle(); it.config[0x58] = byteArrayOf(1) }
        assertThrows(IllegalStateException::class.java) { restore(device) }
        assertEquals(2, device.vendorCalls)
        assertNotNull(device.saved)
    }

    @Test fun persistentStalePassKeepsSnapshotAfterOneRetry() {
        val device = Device().apply { idle() }
        lock(device)
        assertThrows(IllegalStateException::class.java) { restore(device) }
        assertEquals(3, device.vendorCalls)
        assertNotNull(device.saved)
    }

    private fun idleOppo() = Device().apply {
        values["hce_access_card_mode"] = null
        config[0x58] = byteArrayOf(0x74)
        config[0x59] = byteArrayOf()
        config[0x85] = byteArrayOf(1)
        reject = {}
    }

    @Test fun verifiedOppoRejectionRequiresTwoSamplesAndAClearedFreshMarker() {
        for (mode in listOf(null, "0")) {
            val device = idleOppo().apply { values["hce_access_card_mode"] = mode }
            val rejection = assertThrows(OnePlusVendorNfcController.UnchangedRejection::class.java) {
                activate(device)
            }
            assertEquals(7, rejection.original.size)
            assertEquals(mode, rejection.settings.mode)
            assertEquals(2, device.checks)
            assertNull(device.saved)
            assertEquals(1, device.vendorCalls)
            assertEquals(0, device.settingsWrites)
            assertEquals(false, rejection.report.vendorCallSucceeded)
        }
    }

    @Test fun noRetryOnDriftMissingEvidenceOrExistingRecovery() {
        for (scenario in listOf("before", "after", "settings", "config", "firmware", "clear", "pending", "active")) {
            val device = idleOppo().apply {
                when (scenario) {
                    "before" -> unavailableCheck = 1
                    "after" -> unavailableCheck = 2
                    "settings" -> reject = { values["hce_access_card_sak"] = "20" }
                    "config" -> reject = { config[0x59] = byteArrayOf(1) }
                    "firmware" -> reject = { currentFirmware += "-new" }
                    "clear" -> clearFails = true
                    "pending" -> retainOldMarker()
                    "active" -> values["hce_access_card_mode"] = "1"
                }
            }
            val failure = assertThrows(IllegalStateException::class.java) { activate(device) }
            assertFalse(scenario, failure is OnePlusVendorNfcController.UnchangedRejection)
            assertEquals(scenario, scenario !in listOf("active", "before"), device.saved != null)
            assertEquals(1, device.vendorCalls)
            assertEquals(0, device.settingsWrites)
        }
    }

    @Test fun freshPermissionDenialClearsOnlyTheMarkerCreatedBeforeTheRejectedCall() {
        val device = Device().apply { deny = true }
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE)
        assertThrows(SecurityException::class.java) {
            OnePlusVendorNfcController.setCardEnabled(device, byteArrayOf(1, 2, 3, 4), true, report)
        }
        assertNull(device.saved)
        assertEquals(1, device.vendorCalls)
        assertEquals(0, device.settingsWrites)
        assertNull(report.rollbackAttempted)
        assertEquals("CLEARED_AFTER_PERMISSION_DENIAL", report.snapshotState)
    }

    @Test fun olderMarkerClearsOnlyAfterMatchingSettingsAndControllerReadback() {
        val device = Device().apply { deny = true; retainOldMarker() }
        assertEquals("ORIGINAL_STATE_ALREADY_PRESENT", restore(device).result)
        assertNull(device.saved)
        assertEquals(0, device.vendorCalls)
        assertEquals(0, device.settingsWrites)
        assertEquals(1, device.reads)
    }

    @Test fun reportSixDisabledMarkerCannotBeProvenRestoredFromCurrentDefaults() {
        val reportedFirmware = "OnePlus/CPH2747/OP611FL1:17/CP2A.260605.016/" +
                "B.R4T3.55357f5-2eb9868-2eda512:user/release-keys"
        val device = Device().apply {
            currentFirmware = reportedFirmware
            deny = true
            // The report has no saved metadata dump. Even granting the favorable
            // assumption that settings match, it has no pre-write raw baseline.
            values["hce_access_card_mode"] = "0"
            values["hce_access_card_atqa"] = "0400"
            values["hce_access_card_sak"] = "20"
            values["hce_access_card_uid"] = "08000000"
            saved = OnePlusVendorNfcController.Snapshot(
                "0", "0400", "20", "08000000", reportedFirmware)
            config = mutableMapOf(
                0x30 to byteArrayOf(4), 0x31 to byteArrayOf(0),
                0x32 to byteArrayOf(0x20), 0x33 to byteArrayOf(8, 0, 0, 0),
                0x58 to byteArrayOf(0x41), 0x59 to byteArrayOf(), 0x85 to byteArrayOf(1),
            )
        }
        val original = device.saved
        val before = device.values.toMap()
        val report = OemOperationReport(OemOperationReport.Operation.STARTUP_RESTORE)
        assertTrue(OnePlusVendorNfcController.isPermissionBlocked(reportedFirmware, false))
        assertThrows(SecurityException::class.java) {
            OnePlusVendorNfcController.setCardEnabled(device, ByteArray(4), false, report)
        }
        assertSame(original, device.saved)
        assertEquals("RESTORE_PENDING", report.snapshotState)
        assertEquals("0", report.originalGuardMode)
        assertEquals(1, device.vendorCalls)
        assertEquals(0, device.reads)
        assertEquals(0, device.settingsWrites)
        assertEquals(before, device.values)
    }

    @Test fun newActivationCannotDiscardAnOlderSnapshotOnPermissionDenial() {
        val device = Device().apply { retainOldMarker(); deny = true }
        val original = device.saved
        assertThrows(SecurityException::class.java) { activate(device) }
        assertSame(original, device.saved)
        assertEquals(0, device.settingsWrites)
    }

    @Test fun failureAfterVendorSuccessStillRollsBackTheOriginalState() {
        val device = Device().apply { failGuardWrite = true }
        val before = device.values.toMap()
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE)
        assertThrows(IllegalStateException::class.java) {
            OnePlusVendorNfcController.setCardEnabled(device, byteArrayOf(1, 2, 3, 4), true, report)
        }
        assertEquals(true, report.vendorCallSucceeded)
        assertEquals(true, report.rollbackAttempted)
        assertEquals(true, report.rollbackSucceeded)
        assertEquals(2, device.vendorCalls)
        assertEquals(before, device.values)
        assertArrayEquals(originalUid, device.config[0x33])
        assertNull(device.saved)
    }

    @Test fun missingOrDifferentControllerParametersKeepOldSnapshotOnPermissionDenial() {
        for (id in listOf(0x30, 0x31, 0x32, 0x33)) {
            for (missing in listOf(true, false)) {
                val device = Device().apply {
                    deny = true; retainOldMarker()
                    if (missing) config.remove(id) else config[id] = byteArrayOf(0x7F)
                }
                assertThrows(SecurityException::class.java) { restore(device) }
                assertNotNull(device.saved)
                assertEquals(0, device.settingsWrites)
                assertEquals(1, device.vendorCalls)
            }
        }
    }

    @Test fun matchingReadbackAloneCannotClearChangedMetadata() {
        val device = Device().apply {
            deny = true; retainOldMarker(); values["hce_access_card_mode"] = "0"
        }
        assertThrows(SecurityException::class.java) { restore(device) }
        assertNotNull(device.saved)
        assertEquals(0, device.reads)
    }

    @Test fun firmwareChangeBlocksRestorationAndActivationWithoutDroppingOriginal() {
        val device = Device().apply { retainOldMarker(); currentFirmware = "updated-firmware" }
        assertThrows(IllegalStateException::class.java) { restore(device) }
        assertThrows(IllegalStateException::class.java) { activate(device) }
        assertNotNull(device.saved)
        assertEquals(0, device.vendorCalls)
        assertEquals(0, device.settingsWrites)
    }

    @Test fun unavailableReadOnlyApiStillPermitsNormalVendorRestoration() {
        val device = Device().apply { retainOldMarker(); readFails = true }
        assertEquals("SUCCESS", restore(device).result)
        assertNull(device.saved)
        assertEquals(1, device.vendorCalls)
    }

    @Test fun failedMarkerClearDoesNotAllowFallbackAsIfRecoveryCompleted() {
        val device = Device().apply { deny = true; clearFails = true }
        assertThrows(IllegalStateException::class.java) { activate(device) }
        assertNotNull(device.saved)
        assertEquals(1, device.vendorCalls)
    }

    @Test fun cph2745AutoSessionRestoresIdleSettingsAcrossProducts() {
        for (product in listOf("CPH2745IN", "CPH2745EEA", "CPH2745Future")) {
            val device = Device().apply {
                currentFirmware = "OnePlus/$product/OP611FL1:16/test/build:user/release-keys"
                values["hce_access_card_mode"] = "0"
                values["hce_access_card_uid"] = null
            }
            val before = device.values.toMap()
            val result = activate(device)
            assertEquals(OemOperationReport.Path.ONEPLUS_VENDOR_HCE, result.path)
            assertEquals(device.currentFirmware, device.saved!!.fingerprint)
            assertArrayEquals(byteArrayOf(0x20), device.config[0x32])
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), device.config[0x33])

            val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
            OnePlusVendorNfcController.setCardEnabled(device, ByteArray(4), false, stop)
            assertEquals("SUCCESS", stop.result)
            assertEquals(2, device.vendorCalls)
            assertEquals(before, device.values)
            assertNull(device.saved)
        }
    }

    @Test fun successfulCardSwitchesRetainTheFirstBaselineAndRestoreIt() {
        val device = Device()
        val before = device.values.toMap()
        for (length in listOf(4, 7, 10)) {
            val uid = ByteArray(length) { (it + 1).toByte() }
            assertEquals("SUCCESS", activate(device, uid).result)
            assertArrayEquals(uid, device.config[0x33])
            assertEquals("7267181A", device.saved!!.uid)
            assertEquals("0", device.values["hce_access_card_mode"])
        }
        assertEquals("SUCCESS", restore(device).result)
        assertEquals(before, device.values)
        assertArrayEquals(originalUid, device.config[0x33])
        assertNull(device.saved)
    }

    @Test fun safePermissionRoutingIsScopedToTheReportedOnePlusFirmware() {
        val reported = "OnePlus/CPH2747/OP611FL1:17/CP2A.260605.016/B.R4T3.55357f5-2eb9868-2eda512:user/release-keys"
        assertTrue(OnePlusVendorNfcController.isPermissionBlocked(reported, false))
        assertFalse(OnePlusVendorNfcController.isPermissionBlocked(reported, true))
        assertFalse(OnePlusVendorNfcController.isPermissionBlocked(reported + "-other", false))
        assertFalse(OnePlusVendorNfcController.isPermissionBlocked(null, false))
        assertFalse(OnePlusVendorNfcController.isPermissionDenied(SecurityException("WRITE_SECURE_SETTINGS")))
    }
}
