package dev.dunno.emula;

import org.junit.Test;
import static org.junit.Assert.*;

public class NfcAObservationTest {
    @Test public void onlySingleSizeIdentifiersWithTheRandomPrefixAreFlagged() {
        assertTrue(NfcAObservation.randomId(new byte[]{8, 1, 2, 3}));
        assertFalse(NfcAObservation.randomId(new byte[]{1, 8, 2, 3}));
        assertFalse(NfcAObservation.randomId(new byte[]{8, 1, 2, 3, 4, 5, 6}));
        assertFalse(NfcAObservation.randomId(new byte[0]));
        assertFalse(NfcAObservation.randomId(null));
    }

    @Test public void rawByteOrderAndTheDiscoverySakArePreserved() {
        assertEquals("\nATQA 04 00 · SAK 0x20", NfcAObservation.details(new byte[]{4, 0}, (short) 32));
        assertEquals("\nATQA 04 00 · SAK 0x08", NfcAObservation.details(new byte[]{4, 0}, (short) 8));
        assertEquals("", NfcAObservation.details(null, (short) 8));
        assertEquals("", NfcAObservation.details(new byte[]{4}, (short) 8));
    }
}
