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
        Exception readFailure;
        int reads;
        RawOperationReport report;

        Controller() { super("TEST"); }
        @Override void pause() { assertFalse(paused); paused = true; }
        @Override void resume() { assertTrue(paused); paused = false; }

        @Override public Map<Integer, byte[]> readConfiguration(int[] ids, RawOperationReport report,
                RawOperationReport.Operation op, RawOperationReport.Candidate candidate, String stage)
                throws Exception {
            reads++;
            if (readFailure != null) throw readFailure;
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
            report = new RawOperationReport(operation);
            report.candidate = RawOperationReport.Candidate.WATCH_NFC_A;
            return new WatchNfcAProfile(this, this, report, () -> assertFalse(paused));
        }
    }

    @Test public void onlyUidAndManagementBitChangeAndEmptyUidIsRestored() throws Exception {
        Controller c = new Controller();
        String saved = c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot();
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
        assertThrows(IllegalStateException.class, profile::snapshot);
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

    @Test public void failedRestoreGetRestoresBaselineAndDefersVerificationUntilRetry() throws Exception {
        Controller c = new Controller();
        c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID);
        c.readFailure = new IllegalStateException("GET timeout");
        c.reads = 0;
        Exception failure = assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.DEACTIVATE).apply(ORIGINAL, null));
        assertSame(c.readFailure, failure.getCause());
        assertEquals(1, c.reads);
        assertEquals("WATCH_NFC_A_RESTORE_UNVERIFIED", c.report.result);
        assertEquals(ORIGINAL, RawNciCodec.encodeConfiguration(c.values));
        assertFalse(c.paused);

        c.readFailure = null;
        c.sent = null;
        c.profile(RawOperationReport.Operation.DEACTIVATE).apply(ORIGINAL, null);
        assertNull(c.sent);
        assertEquals("WATCH_NFC_A_RESTORED", c.report.result);
    }

    @Test public void failedRollbackKeepsBothErrorsAndOmitsUnmodifiedControl() {
        Controller c = new Controller();
        c.readFailure = new IllegalStateException("GET timeout");
        c.reject = true;
        String saved = ORIGINAL.replace("85=A5", "85=A4").replace("33=;", "33=12131415;");
        Exception failure = assertThrows(IllegalStateException.class, () -> c.profile(
                RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE).apply(saved, null));
        assertEquals("rejected", failure.getMessage());
        assertSame(c.readFailure, failure.getSuppressed()[0]);
        assertArrayEquals(RawNciCodec.nfcid1Payload(new byte[] {0x12, 0x13, 0x14, 0x15}), c.sent);
        assertFalse(c.paused);
    }

    @Test public void failedActivationGetAndInterruptedRestoreNeverWrite() {
        Controller c = new Controller();
        c.readFailure = new IllegalStateException("GET timeout");
        assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID));
        assertNull(c.sent);
        assertFalse(c.paused);
        c.readFailure = new InterruptedException();
        assertThrows(InterruptedException.class,
                () -> c.profile(RawOperationReport.Operation.DEACTIVATE).apply(ORIGINAL, null));
        assertNull(c.sent);
        assertFalse(c.paused);
    }

    @Test public void preserveUidSizeAndRestoreEverySupportedBaseline() throws Exception {
        for (int original : new int[]{0, 4, 7, 10}) {
            for (int requested : new int[]{4, 7, 10}) {
                Controller c = new Controller();
                c.values.put(0x33, new byte[original]);
                String saved = c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot();
                byte[] uid = new byte[requested];
                Arrays.fill(uid, (byte) 0x13);
                WatchNfcAProfile profile = c.profile(RawOperationReport.Operation.ACTIVATE);
                if ((original == 0 ? 4 : original) != requested) {
                    assertThrows(IllegalArgumentException.class, () -> profile.apply(saved, uid));
                    assertNull(c.sent);
                    assertFalse(c.paused);
                    continue;
                }
                profile.apply(saved, uid);
                assertArrayEquals(uid, c.values.get(0x33));
                c.profile(RawOperationReport.Operation.DEACTIVATE).apply(saved, null);
                assertEquals(saved, RawNciCodec.encodeConfiguration(c.values));
            }
        }
    }

    @Test public void invalidBaselineLengthNeverFallsBackOrWrites() {
        Controller c = new Controller();
        c.values.put(0x33, new byte[6]);
        assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot());
        assertNull(c.sent);
    }

    @Test public void rejectAmbiguousReadback() {
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 2, 0x33, 0, 0x33, 0}, true));
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 1, 0x33, 0, 0}, true));
    }
}
