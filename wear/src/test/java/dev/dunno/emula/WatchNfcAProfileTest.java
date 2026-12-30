package dev.dunno.emula;

import org.junit.Test;
import java.util.Arrays;
import java.util.LinkedHashMap;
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
        Integer getStatus;
        Integer setStatus;
        int[] requested;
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
            requested = ids;
            RawOperationReport.RequestRecord request = report.addRequest(op, candidate, stage,
                    "GET_CONFIG", new byte[0]);
            request.frameworkStatus = 0;
            request.controllerStatus = getStatus;
            if (getStatus != null && getStatus != 0) throw new IllegalStateException("GET rejected");
            if (readFailure != null) throw readFailure;
            Map<Integer, byte[]> response = new LinkedHashMap<>();
            for (int id : ids) if (values.containsKey(id)) response.put(id, values.get(id));
            return response;
        }

        @Override public void setConfig(byte[] payload, RawOperationReport report,
                RawOperationReport.Operation op, RawOperationReport.Candidate candidate, String stage) {
            assertTrue(paused);
            assertEquals(RawOperationReport.Candidate.WATCH_NFC_A, candidate);
            assertEquals(report.operation, op);
            assertEquals(report.stage, stage);
            sent = payload;
            RawOperationReport.RequestRecord request = report.addRequest(op, candidate, stage,
                    "SET_CONFIG", payload);
            request.frameworkStatus = 0;
            request.controllerStatus = setStatus;
            if (reject || setStatus != null && setStatus != 0) throw new IllegalStateException("rejected");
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

    @Test public void customSakIsAppliedToSelInfoParameter() throws Exception {
        Controller c = new Controller();
        String saved = c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot();
        c.profile(RawOperationReport.Operation.ACTIVATE).apply(saved, UID, 0x28);
        assertArrayEquals(new byte[] {0x28}, c.values.get(0x32));
        c.profile(RawOperationReport.Operation.DEACTIVATE).apply(saved, null, 0x28);
        assertEquals(ORIGINAL, RawNciCodec.encodeConfiguration(c.values));
    }

    @Test public void manualSakRestoredAfterFailedReadButVerificationStillRequired() throws Exception {
        Controller c = new Controller();
        c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID, 0x08);
        c.readFailure = new IllegalStateException("GET timeout");
        assertThrows(IllegalStateException.class, () -> c.profile(
                RawOperationReport.Operation.DEACTIVATE).apply(ORIGINAL, null, 0x08));
        assertEquals(ORIGINAL, RawNciCodec.encodeConfiguration(c.values));
        assertEquals("WATCH_NFC_A_RESTORE_UNVERIFIED", c.report.result);
        assertFalse(c.paused);
        c.readFailure = null;
        c.sent = null;
        c.profile(RawOperationReport.Operation.DEACTIVATE).apply(ORIGINAL, null, 0x08);
        assertNull(c.sent);
    }

    @Test public void autoOrUnchangedSakNeverOverwritesAnExternalChange() throws Exception {
        for (Integer sak : new Integer[]{null, 0x20}) {
            Controller c = new Controller();
            c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID, sak);
            c.values.put(0x32, new byte[]{8});
            assertThrows(IllegalStateException.class, () -> c.profile(
                    RawOperationReport.Operation.DEACTIVATE).apply(ORIGINAL, null, sak));
            assertArrayEquals(new byte[]{8}, c.values.get(0x32));
            assertArrayEquals(new byte[0], c.values.get(0x33));
            assertFalse(c.paused);
        }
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

    @Test public void rejectedOrIncompleteSnapshotAllowsOnlyAFreshSixParameterRead() throws Exception {
        for (boolean rejected : new boolean[]{true, false}) {
            Controller c = new Controller();
            if (rejected) c.getStatus = 9;
            else c.values.remove(0x5C);
            assertThrows(WatchNfcSession.ProfileFailure.class,
                    () -> c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot());
            c.getStatus = null;
            String saved = c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).fallbackSnapshot(null);
            assertArrayEquals(new int[]{0x85, 0x30, 0x31, 0x32, 0x33, 0x58}, c.requested);
            assertEquals("85=A5;30=06;31=0C;32=20;33=;58=40", saved);
            assertEquals("RAW_FALLBACK_CAPTURED", c.report.result);
            assertNull(c.sent);
        }
    }

    @Test public void fallbackRequiresCompleteValidAndUnchangedOriginalValues() throws Exception {
        Controller c = new Controller();
        WatchNfcAProfile profile = c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
        assertEquals(profile.fallbackSnapshot(null), profile.fallbackSnapshot(ORIGINAL));
        c.values.put(0x30, new byte[]{4});
        assertThrows(IllegalStateException.class, () -> profile.fallbackSnapshot(ORIGINAL));
        c.values.put(0x30, new byte[0]);
        assertThrows(IllegalStateException.class, () -> profile.fallbackSnapshot(null));
        c.values.remove(0x30);
        assertThrows(IllegalStateException.class, () -> profile.fallbackSnapshot(null));
        assertNull(c.sent);
    }

    @Test public void controllerSetRejectionIsDistinctFromMissingResponse() {
        Controller c = new Controller();
        c.setStatus = 9;
        assertThrows(WatchNfcSession.ProfileFailure.class,
                () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID));
        assertFalse(c.paused);
        c.setStatus = null;
        c.reject = true;
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID));
        assertFalse(failure instanceof WatchNfcSession.ProfileFailure);
        c.readFailure = new IllegalStateException("GET timeout");
        assertSame(c.readFailure, assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot()));
    }

    @Test public void mismatchIsRetryableOnlyAfterActivation() {
        Controller c = new Controller() {
            @Override public void setConfig(byte[] payload, RawOperationReport report,
                    RawOperationReport.Operation op, RawOperationReport.Candidate candidate, String stage) {
                super.setConfig(payload, report, op, candidate, stage);
                values.put(0x31, new byte[]{1});
            }
        };
        assertThrows(WatchNfcSession.ProfileFailure.class,
                () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, UID));
        assertFalse(c.paused);
        for (RawOperationReport.Operation op : new RawOperationReport.Operation[]{
                RawOperationReport.Operation.ACTIVATE, RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE}) {
            IllegalStateException failure = assertThrows(IllegalStateException.class, () -> c.profile(op)
                    .apply(ORIGINAL, op == RawOperationReport.Operation.ACTIVATE ? UID : null));
            assertFalse(failure instanceof WatchNfcSession.ProfileFailure);
        }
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
        assertThrows(WatchNfcSession.ProfileFailure.class,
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

    @Test public void cardDeterminesUidLengthAndStopRestoresEveryBaseline() throws Exception {
        for (int original : new int[]{0, 4, 7, 10}) {
            for (int requested : new int[]{4, 7, 10}) {
                for (int control : new int[]{0xA4, 0xA5}) {
                    Controller c = new Controller();
                    byte[] baseline = new byte[original];
                    Arrays.fill(baseline, (byte) 0x21);
                    c.values.put(0x33, baseline);
                    c.values.put(0x85, new byte[]{(byte) control});
                    String saved = c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot();
                    byte[] uid = new byte[requested];
                    Arrays.fill(uid, (byte) 0x13);
                    c.profile(RawOperationReport.Operation.ACTIVATE).apply(saved, uid);
                    assertArrayEquals(uid, c.values.get(0x33));
                    assertArrayEquals(new byte[]{(byte) 0xA4}, c.values.get(0x85));
                    assertEquals(control == 0xA5 ? 2 : 1, c.sent[0]);
                    assertFalse(c.paused);
                    c.profile(RawOperationReport.Operation.DEACTIVATE).apply(saved, null);
                    assertEquals(saved, RawNciCodec.encodeConfiguration(c.values));
                    assertFalse(c.paused);
                }
            }
        }
    }

    @Test public void unsupportedCardSizeIsRejectedBeforeIo() {
        Controller c = new Controller();
        for (int size : new int[]{0, 3, 5, 6, 8, 9, 11}) {
            assertThrows(IllegalArgumentException.class,
                    () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, new byte[size]));
        }
        assertEquals(0, c.reads);
        assertNull(c.sent);
    }

    @Test public void truncatedLongUidFailsVerificationAndRollbackRestoresEmptyBaseline() throws Exception {
        Controller c = new Controller() {
            @Override void resume() {
                super.resume();
                if (values.get(0x33).length == 10) values.put(0x33, new byte[4]);
            }
        };
        assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.ACTIVATE).apply(ORIGINAL, new byte[10]));
        c.profile(RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE).apply(ORIGINAL, null);
        assertEquals(ORIGINAL, RawNciCodec.encodeConfiguration(c.values));
        assertFalse(c.paused);
    }

    @Test public void invalidBaselineLengthNeverFallsBackOrWrites() {
        Controller c = new Controller();
        c.values.put(0x33, new byte[6]);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> c.profile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).snapshot());
        assertFalse(failure instanceof WatchNfcSession.ProfileFailure);
        assertNull(c.sent);
    }

    @Test public void rejectAmbiguousReadback() {
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 2, 0x33, 0, 0x33, 0}));
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 1, 0x33, 0, 0}));
    }
}
