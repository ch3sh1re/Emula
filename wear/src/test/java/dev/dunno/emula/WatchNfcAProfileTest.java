package dev.dunno.emula;

import org.junit.Test;
import java.util.Arrays;
import java.util.Map;

import static org.junit.Assert.*;

public class WatchNfcAProfileTest {
    private static final String ORIGINAL = "30=06;31=0C;32=20;33=;58=40;59=;5B=01;5C=01;85=A5";
    private static final byte[] UID = {1, 2, 3, 4};

    private static class Controller extends LegacyNfcController.PollingControl
            implements LegacyNfcController.ConfigurationIo {
        Map<Integer, byte[]> values = RawNciCodec.decodeConfiguration(ORIGINAL);
        boolean paused;
        boolean reject;
        byte[] sent;

        Controller() { super("TEST"); }
        @Override void pause() { assertFalse(paused); paused = true; }
        @Override void resume() { assertTrue(paused); paused = false; }

        @Override public Map<Integer, byte[]> readConfiguration(int[] ids, RawOperationReport report,
                RawOperationReport.Operation op, RawOperationReport.Candidate candidate, String stage) {
            return values;
        }

        @Override public void setConfig(byte[] payload, RawOperationReport report,
                RawOperationReport.Operation op, RawOperationReport.Candidate candidate, String stage) {
            assertTrue(paused);
            assertEquals(RawOperationReport.Candidate.WATCH_NFC_A, candidate);
            assertEquals(report.operation, op);
            assertEquals(report.stage, stage);
            sent = payload;
            if (reject) throw new IllegalStateException("rejected");
            for (int i = 1; i < payload.length;) {
                int id = payload[i++] & 255;
                int size = payload[i++];
                values.put(id, Arrays.copyOfRange(payload, i, i + size));
                i += size;
            }
        }

        WatchNfcAProfile profile(RawOperationReport.Operation operation) {
            RawOperationReport report = new RawOperationReport(operation);
            report.candidate = RawOperationReport.Candidate.WATCH_NFC_A;
            return new WatchNfcAProfile(this, this, report, () -> assertFalse(paused));
        }
    }

    @Test public void onlyUidAndManagementBitChangeAndEmptyUidIsRestored() throws Exception {
        Controller c = new Controller();
        String saved = c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot(UID);
        c.profile(RawOperationReport.Operation.ACTIVATE).apply(saved, UID);
        assertArrayEquals(new byte[] {2, (byte) 0x85, 1, (byte) 0xA4, 0x33, 4, 1, 2, 3, 4}, c.sent);
        c.profile(RawOperationReport.Operation.DEACTIVATE).apply(saved, null);
        assertEquals(ORIGINAL, RawNciCodec.encodeConfiguration(c.values));
        c.sent = null;
        c.profile(RawOperationReport.Operation.DEACTIVATE).apply(saved, null);
        assertNull(c.sent);
    }

    @Test public void unchangedControlIsOmittedAndPollingResumesOnFailure() throws Exception {
        Controller c = new Controller();
        c.values.put(0x85, new byte[] {0});
        c.reject = true;
        String saved = RawNciCodec.encodeConfiguration(c.values);
        assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(saved, UID));
        assertArrayEquals(RawNciCodec.nfcid1Payload(UID), c.sent);
        assertFalse(c.paused);
    }

    @Test public void incompleteOrStaleSnapshotNeverWrites() {
        Controller c = new Controller();
        c.values.remove(0x5C);
        WatchNfcAProfile profile = c.profile(RawOperationReport.Operation.ACTIVATE);
        assertThrows(IllegalStateException.class, () -> profile.snapshot(UID));
        assertThrows(IllegalStateException.class, () -> profile.apply(ORIGINAL, UID));
        assertNull(c.sent);
        assertFalse(c.paused);
    }

    @Test public void detectsResetAfterResume() {
        Controller c = new Controller() {
            @Override void resume() { super.resume(); values.put(0x33, new byte[0]); }
        };
        assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID));
        assertFalse(c.paused);
    }

    @Test public void rejectAmbiguousReadback() {
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 2, 0x33, 0, 0x33, 0}, true));
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 1, 0x33, 0, 0}, true));
    }
}
