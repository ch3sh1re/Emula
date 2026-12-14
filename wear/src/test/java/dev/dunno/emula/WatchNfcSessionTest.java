package dev.dunno.emula;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class WatchNfcSessionTest {
    private static final byte[] UID = {1, 2, 3, 4};

    private static final class Fixture implements WatchNfcSession.Store, WatchNfcSession.Backend {
        final List<String> events = new ArrayList<>();
        WatchNfcSession.Pending pending;
        boolean stale;
        boolean failSave;
        boolean failActivate;
        boolean failRestore;
        String snapshot = "30=06;31=0C;32=20;33=;58=40;59=;5B=01;5C=01;85=01";
        WatchNfcSession.Path standard;

        WatchNfcSession session(String firmware) {
            return new WatchNfcSession(this, this, firmware);
        }

        @Override public WatchNfcSession.Pending load() { return pending; }
        @Override public void save(WatchNfcSession.Pending value) throws Exception {
            events.add("save:" + value.active);
            if (failSave) throw new Exception("disk unavailable");
            pending = value;
        }
        @Override public void clear() { events.add("clear"); pending = null; }
        @Override public WatchNfcSession.Path standardPath(int originalLength, int cardLength) {
            events.add("mismatch:" + originalLength + "/" + cardLength);
            return standard;
        }
        @Override public String snapshot(WatchNfcSession.Path path) {
            events.add("snapshot");
            if (snapshot == null) throw new IllegalStateException("GET failed");
            return snapshot;
        }
        @Override public void activate(WatchNfcSession.Path path, byte[] uid, String original)
                throws Exception {
            events.add("activate:" + path);
            assertNotNull(pending);
            assertFalse(pending.active);
            if (path.isRaw()) assertEquals(snapshot, original);
            if (stale) throw new WatchNfcSession.BeforeWriteFailure(new Exception("stale"));
            if (failActivate) throw new Exception("controller failure");
        }
        @Override public void restore(WatchNfcSession.Pending original) throws Exception {
            events.add("restore:" + original.path);
            if (failRestore) throw new Exception("rollback failure");
        }
    }

    @Test public void selectedProfileNeverSilentlySwitchesToOemOnFailedRead() {
        Fixture f = new Fixture();
        f.snapshot = null;
        assertThrows(IllegalStateException.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
        assertNull(f.pending);
        assertEquals(List.of("snapshot"), f.events);
    }

    @Test public void watch7ChoosesByOriginalSizeAndPersistsActualPathForTimedRecovery() throws Exception {
        for (int original : new int[]{0, 4, 7, 10}) {
            for (int size : new int[]{4, 7, 10}) {
                for (WatchNfcSession.Path standard : List.of(WatchNfcSession.Path.OEM, WatchNfcSession.Path.RAW)) {
                    Fixture f = new Fixture();
                    f.standard = standard;
                    f.snapshot = f.snapshot.replace("33=;", "33=" + "01".repeat(original) + ";");
                    int effective = original == 0 ? 4 : original;
                    WatchNfcSession.Path expected = size == effective ? WatchNfcSession.Path.WATCH_NFC_A : standard;
                    f.session("fw").activate("c", new byte[size], WatchNfcSession.Path.WATCH_NFC_A,
                            true, "tile", 5000);
                    assertEquals(expected, f.pending.path);
                    assertEquals(expected.isRaw() ? f.snapshot : "", f.pending.snapshot);
                    assertTrue(f.pending.isDue("tile", 5000));
                    assertEquals(size != effective, f.events.contains("mismatch:" + effective + "/" + size));
                    f.session("fw").restore();
                    assertTrue(f.events.contains("restore:" + expected));
                    assertNull(f.pending);
                }
            }
        }
    }

    @Test public void staleWatchSnapshotIsDiscardedWithoutRollbackWrites() {
        Fixture f = new Fixture();
        f.stale = true;
        assertThrows(WatchNfcSession.BeforeWriteFailure.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
        assertNull(f.pending);
        assertEquals(List.of("snapshot", "save:false", "activate:WATCH_NFC_A", "clear"), f.events);
    }

    @Test public void watch7SavesBeforeApprovedActivationAndRecoversAfterRestart() throws Exception {
        Fixture f = new Fixture();
        f.session("fw1").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true);
        assertEquals(List.of("snapshot", "save:false", "activate:WATCH_NFC_A", "save:true"), f.events);
        assertThrows(IllegalStateException.class, () -> f.session("fw2").restore());
        f.session("fw1").restore();
        assertNull(f.pending);
        assertTrue(f.events.contains("restore:WATCH_NFC_A"));
    }

    @Test public void rawSnapshotIsDurableBeforeWriteAndRetainedUntilVerifiedRestore() throws Exception {
        Fixture f = new Fixture();
        WatchNfcSession session = f.session("fw1");
        session.activate("card1", UID, WatchNfcSession.Path.RAW, true);
        assertEquals(List.of("snapshot", "save:false", "activate:RAW", "save:true"), f.events);
        assertTrue(f.pending.active);
        assertEquals("fw1", f.pending.firmware);
        session.restore();
        assertEquals(List.of("snapshot", "save:false", "activate:RAW", "save:true", "restore:RAW", "clear"), f.events);
        assertNull(f.pending);
    }

    @Test public void oldAlarmCannotStopTheSameCardAfterReactivation() throws Exception {
        Fixture f = new Fixture();
        WatchNfcSession session = f.session("fw1");
        session.activate("card", UID, WatchNfcSession.Path.OEM, false, "first", 3000);
        assertFalse(f.pending.isDue("first", 2999));
        assertTrue(f.pending.isDue("first", 3000));
        session.restore();
        session.activate("card", UID, WatchNfcSession.Path.OEM, false, "second", 3100);
        assertFalse(f.pending.isDue("first", 4000));
        assertTrue(f.pending.isDue("second", 4000));
        session.restore();
        session.activate("card", UID, WatchNfcSession.Path.OEM, false);
        assertFalse(f.pending.isDue("second", 4000));
        assertFalse(f.pending.isDue("", 4000));
    }

    @Test public void failedTimedRestoreKeepsItsOriginalSnapshotAndTimerIdentity() throws Exception {
        Fixture f = new Fixture();
        WatchNfcSession session = f.session("fw1");
        session.activate("a", UID, WatchNfcSession.Path.RAW, true, "test", 5000);
        f.failRestore = true;
        assertThrows(Exception.class, session::restore);
        assertEquals(f.snapshot, f.pending.snapshot);
        assertTrue(f.pending.isDue("test", 5001));
        f.failRestore = false;
        session.restore();
        assertNull(f.pending);
    }

    @Test public void rawRequiresConsentBeforeAnyProbeOrWrite() {
        Fixture f = new Fixture();
        for (WatchNfcSession.Path path : List.of(WatchNfcSession.Path.RAW, WatchNfcSession.Path.WATCH_NFC_A)) {
            assertThrows(IllegalStateException.class,
                    () -> f.session("fw1").activate("c", UID, path, false));
            assertThrows(IllegalStateException.class,
                    () -> f.session("fw2").activate("c", UID, path,
                            WatchActivationPolicy.hasConsent("fw2", "fw1"), "tile", 5000));
        }
        assertTrue(f.events.isEmpty());
    }

    @Test public void missingSnapshotAndFailedPersistenceNeverReachActivation() {
        Fixture f = new Fixture();
        f.snapshot = "";
        assertThrows(IllegalStateException.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.RAW, true));
        assertEquals(List.of("snapshot"), f.events);
        f.events.clear();
        f.snapshot = "33=01";
        f.failSave = true;
        assertThrows(Exception.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.RAW, true));
        assertEquals(List.of("snapshot", "save:false"), f.events);
    }

    @Test public void activationFailureRollsBackBeforeClearingSnapshot() {
        Fixture f = new Fixture();
        f.failActivate = true;
        Exception failure = assertThrows(Exception.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.RAW, true));
        assertEquals("controller failure", failure.getMessage());
        assertEquals(List.of("snapshot", "save:false", "activate:RAW", "restore:RAW", "clear"), f.events);
        assertNull(f.pending);
    }

    @Test public void rollbackFailurePreservesBothFailuresAndRecoveryAcrossNewSession() throws Exception {
        Fixture f = new Fixture();
        f.failActivate = true;
        f.failRestore = true;
        Exception failure = assertThrows(Exception.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.RAW, true));
        assertEquals("controller failure", failure.getMessage());
        assertEquals("rollback failure", failure.getSuppressed()[0].getMessage());
        assertNotNull(f.pending);
        assertFalse(f.pending.active);
        f.failRestore = false;
        f.session("fw1").restore();
        assertNull(f.pending);
    }

    @Test public void firmwareChangeBlocksRecoveryWriteAndKeepsOriginalSnapshot() throws Exception {
        Fixture f = new Fixture();
        f.session("fw1").activate("c", UID, WatchNfcSession.Path.RAW, true);
        f.events.clear();
        assertThrows(IllegalStateException.class, () -> f.session("fw2").restore());
        assertTrue(f.events.isEmpty());
        assertEquals("fw1", f.pending.firmware);
    }

    @Test public void newInstallDoesNotResetNfcAndOemDoesNotRequireRawApi() throws Exception {
        Fixture f = new Fixture();
        f.session("fw1").restore();
        assertTrue(f.events.isEmpty());
        f.session("fw1").activate("c", UID, WatchNfcSession.Path.OEM, false);
        assertEquals(List.of("save:false", "activate:OEM", "save:true"), f.events);
    }

    @Test public void pendingSessionMustBeRestoredBeforeSwitchingCards() throws Exception {
        Fixture f = new Fixture();
        f.session("fw1").activate("c1", UID, WatchNfcSession.Path.OEM, false);
        f.events.clear();
        assertThrows(IllegalStateException.class,
                () -> f.session("fw1").activate("c2", UID, WatchNfcSession.Path.RAW, true));
        assertTrue(f.events.isEmpty());
        assertEquals("c1", f.pending.cardId);
    }

    @Test public void oemFailureRestoresWithoutRawProbeAndClearsRecoveryOnlyAfterSuccess() {
        Fixture f = new Fixture();
        f.failActivate = true;
        Exception failure = assertThrows(Exception.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.OEM, false));
        assertEquals("controller failure", failure.getMessage());
        assertEquals(List.of("save:false", "activate:OEM", "restore:OEM", "clear"), f.events);
        assertNull(f.pending);
    }

    @Test public void oemRollbackFailureRetainsRecoveryAndBothErrorsUntilRetry() throws Exception {
        Fixture f = new Fixture();
        f.failActivate = true;
        f.failRestore = true;
        Exception failure = assertThrows(Exception.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.OEM, false));
        assertEquals("controller failure", failure.getMessage());
        assertEquals("rollback failure", failure.getSuppressed()[0].getMessage());
        assertEquals(WatchNfcSession.Path.OEM, f.pending.path);
        assertFalse(f.pending.active);
        assertEquals(List.of("save:false", "activate:OEM", "restore:OEM"), f.events);
        f.failRestore = false;
        f.session("fw1").restore();
        assertNull(f.pending);
        assertEquals(List.of("save:false", "activate:OEM", "restore:OEM", "restore:OEM", "clear"), f.events);
    }

    @Test public void invalidUidNeverSavesOrCallsOemBackend() {
        Fixture f = new Fixture();
        for (byte[] uid : new byte[][] {null, new byte[0], new byte[3], new byte[5], new byte[8]}) {
            assertThrows(IllegalArgumentException.class,
                    () -> f.session("fw1").activate("c", uid, WatchNfcSession.Path.OEM, false));
        }
        assertTrue(f.events.isEmpty());
        assertNull(f.pending);
    }

    @Test public void watchDiscoveryOverrideRequiresFirmwareOptInAndLeavesPhonesUnchanged() {
        assertTrue(RawNfcDeviceCatalog.prefersWatchDiscoveryControl(37, true, true));
        assertFalse(RawNfcDeviceCatalog.prefersWatchDiscoveryControl(37, true, false));
        assertFalse(RawNfcDeviceCatalog.prefersWatchDiscoveryControl(37, false, true));
        assertFalse(RawNfcDeviceCatalog.prefersWatchDiscoveryControl(34, true, true));
        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(37, "samsung", "phone"));
    }
}
