package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Test

class NfcNotificationStateTest {
    @Test fun eachAutoTransitionHasADistinctStatus() {
        assertEquals(NfcNotificationState.AUTO_STANDARD, NfcNotificationState.resolve(false, true, false, false))
        assertEquals(NfcNotificationState.SWITCHING, NfcNotificationState.resolve(true, true, false, true))
        assertEquals(NfcNotificationState.AUTO_PASS, NfcNotificationState.resolve(false, true, true, true))
        assertEquals(NfcNotificationState.RECOVERY, NfcNotificationState.resolve(false, false, false, true))
        assertEquals(NfcNotificationState.IDLE, NfcNotificationState.resolve(false, false, false, false))
    }

    @Test fun pendingOriginalIsExpectedDuringActivationButNeverShownAsStandardWhenOrphaned() {
        assertEquals(NfcNotificationState.MANUAL_PASS, NfcNotificationState.resolve(false, false, true, true))
        assertEquals(NfcNotificationState.RECOVERY, NfcNotificationState.resolve(false, true, false, true))
        assertEquals(NfcNotificationState.SWITCHING, NfcNotificationState.resolve(true, false, false, true))
    }
}
