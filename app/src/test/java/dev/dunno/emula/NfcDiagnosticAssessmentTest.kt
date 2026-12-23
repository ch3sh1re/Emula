package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class NfcDiagnosticAssessmentTest {
    private fun raw() = RawOperationReport(RawOperationReport.Operation.ACTIVATE)
    private fun request(report: RawOperationReport, framework: Int, controller: Int?, command: String = "SET_CONFIG") =
        report.addRequest(report.operation, RawOperationReport.Candidate.LEGACY_PROFILE, command, command,
            byteArrayOf(1, 0x33)).apply {
            frameworkStatus = framework
            controllerStatus = controller
            rx = controller?.let { byteArrayOf(it.toByte()) }
        }

    @Test fun uidRejectionDoesNotImplySuccessfulRollback() {
        val report = raw().apply {
            candidate = RawOperationReport.Candidate.UID_ONLY
            pauseSucceeded = true
            resumeSucceeded = true
            primaryFailure = "rejected"
            stage = "FAILED"
        }
        val request = report.addRequest(report.operation, report.candidate, "SET_WHILE_PAUSED",
            "SET_CONFIG", RawNciCodec.uidOnlyPayload(byteArrayOf(0x45, 0x4d, 0x55, 0x4c))).apply {
            frameworkStatus = 0
            controllerStatus = 9
            reportedParameterIds = listOf(0x33)
            rx = byteArrayOf(9, 1, 0x33)
        }
        fun finding() = NfcDiagnosticAssessment.assessRaw(report)
        assertEquals("RAW_UID_REJECTED", finding().code)
        assertFalse(finding().evidence.contains("verified"))
        report.rollback = RawOperationReport(RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE).apply {
            candidate = report.candidate
            stage = "COMPLETE"
            result = "ORIGINAL_CONFIG_ALREADY_PRESENT"
        }
        assertTrue(finding().evidence.contains("original NFC settings verified"))
        report.rollbackFailure = "failed"
        assertEquals("RAW_RECOVERY_FAILED", finding().code)
        report.rollbackFailure = null
        request.frameworkStatus = 3
        assertEquals("RAW_FRAMEWORK_FAILED_WITH_RESPONSE", finding().code)
        request.frameworkStatus = 0
        request.tx[0] = 2
        assertEquals("RAW_CONFIG_REJECTED", finding().code)
        request.tx[0] = 1
        request.reportedParameterIds = listOf(0x30, 0x33)
        assertEquals("RAW_CONFIG_REJECTED", finding().code)
    }

    @Test fun vendorFalseIsDistinctFromDenialAndRecoveryFailure() {
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
            path = OemOperationReport.Path.ONEPLUS_VENDOR_HCE
            stage = "FAILED"
            failure = "setHceTypeAConfig returned false"
            vendorCallSucceeded = false
        }
        fun code() = NfcDiagnosticAssessment.assessOem(report, true).code
        assertEquals("OEM_VENDOR_RETURNED_FALSE", code())
        report.rollbackFailure = "restore failed"
        assertEquals("OEM_RECOVERY_FAILED", code())
        report.rollbackFailure = null
        report.vendorCallSucceeded = null
        report.failure = "SecurityException"
        assertEquals("OEM_PERMISSION_DENIED", code())
    }

    @Test
    fun report7ControllerRejectionIsNotAnApiOrTransportFailure() {
        val report = raw().apply { stage = "FAILED"; primaryFailure = "SET_CONFIG rejected"; pauseSucceeded = true; resumeSucceeded = true }
        request(report, 0, 9).apply {
            failure = "NCI INVALID_PARAM"
            reportedParameterIds = listOf(0x85, 0x30, 0x31, 0x32, 0x33, 0x58)
        }
        report.rollback = RawOperationReport(RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE).apply {
            stage = "COMPLETE"; result = "ORIGINAL_CONFIG_ALREADY_PRESENT"
        }
        assertEquals("RAW_CONFIG_REJECTED", NfcDiagnosticAssessment.assessRaw(report).code)
        val probe = RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).apply { result = "OK" }
        assertEquals("RAW_READABLE", NfcDiagnosticAssessment.assessProbe(probe, null).code)
        assertEquals("RAW_CONFIG_REJECTED", NfcDiagnosticAssessment.assessRaw(report).code)
    }

    @Test
    fun frameworkFailureWithOkControllerStillRequiresTransportInvestigation() {
        val probe = RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).apply { result = "FAILED" }
        request(probe, 3, 0, "GET_CONFIG")
        assertEquals("RAW_FRAMEWORK_FAILED_WITH_RESPONSE", NfcDiagnosticAssessment.assessProbe(probe, null).code)
        val text = NfcDiagnosticAssessment.format(true, true, false, true, false, null, null,
            probe, null, false, null)
        assertFalse(text.contains("Probe scope:"))
        assertTrue(text.contains("RAW_FRAMEWORK_FAILED_WITH_RESPONSE"))
        assertTrue(text.contains("framework FAILED; controller OK"))
        assertTrue(text.contains("Last raw operation: RAW_NOT_TESTED"))
        assertTrue(text.contains("External reader: not verified"))
        assertFalse(text.contains("Next:"))
        assertFalse(text.contains("Checks:"))
    }

    @Test
    fun stopDoesNotReplaceActivationOrVerifyItWithAnIdleSample() {
        val start = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
            path = OemOperationReport.Path.ANDROID_OEM_EXTENSION
            stage = "COMPLETE"
            androidStatus = 0
            result = "SUCCESS"
        }
        val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE).apply {
            path = start.path
            stage = "COMPLETE"
            androidStatus = 0
            result = "SUCCESS"
        }
        val history = PhoneActivationEvidence.capture(null, null, start, null, true)
        val probe = RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).apply { result = "OK" }
        val stopped = NfcDiagnosticAssessment.format(true, true, true, true, false, stop, null,
            probe, null, false, history)
        assertTrue(stopped.contains("Last OEM operation: OEM_DEACTIVATION_ACCEPTED"))
        assertTrue(stopped.contains("Most recent card activation (OEM): OEM_ACCEPTED_READER_REQUIRED"))
        assertTrue(stopped.contains("Probe scope: No card active in Emula"))
        assertTrue(stopped.contains("External reader: not verified"))
        assertFalse(stopped.contains("OEM_ACTIVATION_NOT_ESTABLISHED"))
        assertFalse(stopped.contains("OEM_RESTORE_VERIFIED"))
        val active = NfcDiagnosticAssessment.format(true, true, true, true, false, start, null,
            probe, null, true, history)
        assertFalse(active.contains("Probe scope:"))
        assertFalse(active.contains("Most recent card activation"))
        assertTrue(active.contains("Emula shows a card active: yes"))
    }

    @Test
    fun onlyACompletedAndroidStopWithZeroStatusCanBeAccepted() {
        val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE).apply {
            path = OemOperationReport.Path.ANDROID_OEM_EXTENSION
            stage = "COMPLETE"
        }
        fun code() = NfcDiagnosticAssessment.assessOem(stop, true).code
        assertNotEquals("OEM_DEACTIVATION_ACCEPTED", code())
        stop.androidStatus = 1
        assertNotEquals("OEM_DEACTIVATION_ACCEPTED", code())
        stop.androidStatus = 0
        stop.stage = "FAILED"
        assertNotEquals("OEM_DEACTIVATION_ACCEPTED", code())
        stop.stage = "COMPLETE"
        stop.failure = "service error"
        assertEquals("OEM_OPERATION_FAILED", code())
        stop.rollbackFailure = "rollback error"
        assertEquals("OEM_RECOVERY_FAILED", code())
    }

    @Test
    fun absentResponseAndExplicitFrameworkRejectionHaveDifferentNextDirections() {
        for ((framework, expected) in listOf(0 to "RAW_RESPONSE_MISSING", 1 to "RAW_FRAMEWORK_REJECTED",
                2 to "RAW_FRAMEWORK_REJECTED", 3 to "RAW_FRAMEWORK_FAILED")) {
            val probe = RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).apply { result = "FAILED" }
            request(probe, framework, null, "GET_CONFIG")
            assertEquals(expected, NfcDiagnosticAssessment.assessProbe(probe, null).code)
        }
    }

    @Test
    fun completeReadAfterSingleFallbackDoesNotRetainBatchRejectionAsBlocker() {
        val probe = RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).apply { result = "OK" }
        request(probe, 0, 9, "GET_CONFIG")
        request(probe, 0, 0, "GET_CONFIG")
        assertEquals("RAW_READABLE", NfcDiagnosticAssessment.assessProbe(probe, null).code)
    }

    @Test
    fun successfulActivationFallbackDoesNotRetainRejectedCandidateAsBlocker() {
        val report = raw().apply { stage = "COMPLETE"; result = "LEGACY_UID_VERIFIED" }
        request(report, 0, 9).failure = "first candidate failed"
        request(report, 0, 0)
        assertEquals("RAW_READBACK_VERIFIED_READER_REQUIRED", NfcDiagnosticAssessment.assessRaw(report).code)
    }

    @Test
    fun restorationIsNotMisreportedAsSuccessfulActivation() {
        val report = RawOperationReport(RawOperationReport.Operation.DEACTIVATE).apply {
            stage = "COMPLETE"; result = "ORIGINAL_CONFIG_RESTORED"
        }
        assertEquals("RAW_RESTORE_RECORDED", NfcDiagnosticAssessment.assessRaw(report).code)
        val oem = OemOperationReport(OemOperationReport.Operation.STARTUP_RESTORE).apply { stage = "COMPLETE"; result = "SUCCESS" }
        assertEquals("OEM_ACTIVATION_NOT_ESTABLISHED", NfcDiagnosticAssessment.assessOem(oem, true).code)
    }

    @Test
    fun acceptedButUnverifiedWriteDoesNotProveReadback() {
        val report = raw().apply { stage = "COMPLETE"; result = "ACCEPTED" }
        request(report, 0, 0)
        assertEquals("RAW_READBACK_REQUIRED", NfcDiagnosticAssessment.assessRaw(report).code)
    }

    @Test
    fun uidMismatchDirectsInvestigationToReadbackAndPersistence() {
        for (result in listOf("UID_READBACK_MISMATCH", "UID_OVERWRITTEN_AFTER_RESUME")) {
            val report = raw().apply { this.result = result; stage = "FAILED"; primaryFailure = "mismatch" }
            request(report, 0, 0)
            assertEquals("UID_PERSISTENCE_FAILED", NfcDiagnosticAssessment.assessRaw(report).code)
        }
    }

    @Test
    fun recoveryFailureTakesPriorityOverPrimaryControllerRejection() {
        val report = raw().apply { primaryFailure = "rejected"; rollbackFailure = "restore failed" }
        request(report, 0, 9)
        assertEquals("RAW_RECOVERY_FAILED", NfcDiagnosticAssessment.assessRaw(report).code)
        report.rollbackFailure = null
        report.resumeSucceeded = false
        assertEquals("RAW_RECOVERY_FAILED", NfcDiagnosticAssessment.assessRaw(report).code)
    }

    @Test
    fun failedPauseIsDistinguishedFromControllerFailure() {
        val report = raw().apply { pauseSucceeded = false; pauseFailure = "OEM pause rejected" }
        assertEquals("DISCOVERY_PAUSE_FAILED", NfcDiagnosticAssessment.assessRaw(report).code)
    }

    @Test
    fun onlyPocoTmsPreflightHasTheUnrecognizedBaselineFinding() {
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
            path = OemOperationReport.Path.POCO_TMS_HCE
            stage = "CHECK_TMS_BASELINE"
            failure = "Unrecognized baseline"
        }
        assertEquals("OEM_BASELINE_UNRECOGNIZED", NfcDiagnosticAssessment.assessOem(report, true).code)
        report.stage = "ACTIVATE"
        assertEquals("OEM_OPERATION_FAILED", NfcDiagnosticAssessment.assessOem(report, true).code)
    }

    @Test
    fun pocoConsentAndVerifiedStopHaveDistinctFindings() {
        val pending = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
            path = OemOperationReport.Path.POCO_TMS_HCE
            stage = "CONFIRM_TMS_PROFILE"
            result = "CONFIRMATION_REQUIRED"
        }
        assertEquals("OEM_CONFIRMATION_REQUIRED", NfcDiagnosticAssessment.assessOem(pending, true).code)
        val stopped = OemOperationReport(OemOperationReport.Operation.DEACTIVATE).apply {
            path = OemOperationReport.Path.POCO_TMS_HCE
            stage = "COMPLETE"
            result = "ORIGINAL_CONFIG_VERIFIED"
        }
        assertEquals("OEM_RESTORE_VERIFIED", NfcDiagnosticAssessment.assessOem(stopped, true).code)
        stopped.failure = "Original readback still differs"
        assertEquals("OEM_OPERATION_FAILED", NfcDiagnosticAssessment.assessOem(stopped, true).code)
    }

    @Test
    fun oemPermissionFailureIsPreservedEvenWhenApiResolves() {
        val report = OemOperationReport(OemOperationReport.Operation.STARTUP_RESTORE).apply {
            failure = "SecurityException: com.oplus.permission.safe.NFC"
        }
        val finding = NfcDiagnosticAssessment.assessOem(report, true)
        assertEquals("OEM_PERMISSION_DENIED", finding.code)
        assertTrue(finding.evidence.contains("com.oplus.permission.safe.NFC"))
    }

    @Test
    fun oemSuccessStillRequiresExternalReaderEvidence() {
        val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply { stage = "COMPLETE"; result = "SUCCESS" }
        assertEquals("OEM_ACCEPTED_READER_REQUIRED", NfcDiagnosticAssessment.assessOem(report, true).code)
    }

    @Test
    fun currentPrerequisitesAreIndependentOfOldOperationFailures() {
        fun check(enabled: Boolean, permission: Boolean, oem: Boolean, raw: Boolean, recovery: Boolean) =
            NfcDiagnosticAssessment.prerequisites(enabled, permission, oem, raw, recovery).code
        assertEquals("NFC_DISABLED", check(false, true, true, true, false))
        assertEquals("APP_PERMISSION_MISSING", check(true, false, true, true, false))
        assertEquals("RECOVERY_PENDING", check(true, true, true, true, true))
        assertEquals("FIRMWARE_API_MISSING", check(true, true, false, false, false))
        assertEquals("API_CHECKS_PASSED", check(true, true, true, false, false))
        assertEquals("API_CHECKS_PASSED", check(true, true, false, true, false))
    }

    @Test
    fun missingAndPartialEvidenceDoNotDeclareUnsupportedHardware() {
        assertEquals("RAW_NOT_TESTED", NfcDiagnosticAssessment.assessRaw(null).code)
        assertEquals("PROBE_NOT_RUN", NfcDiagnosticAssessment.assessProbe(null, null).code)
        assertEquals("PROBE_UNAVAILABLE", NfcDiagnosticAssessment.assessProbe(null, "SecurityException").code)
        val partial = RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).apply { result = "PARTIAL_RESULT" }
        request(partial, 0, 0, "GET_CONFIG")
        assertEquals("RAW_PROBE_INCOMPLETE", NfcDiagnosticAssessment.assessProbe(partial, null).code)
    }

    @Test
    fun missingOptionalHistoryDoesNotInvalidateAnOtherwiseCompleteLegacySnapshot() {
        val values = listOf(0x85, 0x30, 0x31, 0x32, 0x33, 0x58).associateWith { byteArrayOf(0) }
        assertTrue(LegacyNfcController.isCompleteExperimentalSnapshot(values))
        val partial = RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).apply { result = "PARTIAL_RESULT" }
        request(partial, 0, 0, "GET_CONFIG")
        assertEquals("RAW_PROBE_INCOMPLETE", NfcDiagnosticAssessment.assessProbe(partial, null).code)
    }
}
