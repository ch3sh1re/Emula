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
        boolean failActiveSave;
        boolean failClear;
        boolean failActivate;
        boolean failRestore;
        boolean incompleteProfile;
        WatchNfcSession.ProfileFailure rejection;
        String legacy = "85=01;30=06;31=0C;32=20;33=;58=40";
        long now;
        long probeTime;
        long saveTime;
        String snapshot = "30=06;31=0C;32=20;33=;58=40;59=;5B=01;5C=01;85=01";
        byte[] activatedUid;

        WatchNfcSession session(String firmware) {
            return new WatchNfcSession(this, this, firmware);
        }

        @Override public WatchNfcSession.Pending load() { return pending; }
        @Override public void save(WatchNfcSession.Pending value) throws Exception {
            events.add("save:" + value.active);
            if (failSave || value.active && failActiveSave) throw new Exception("disk unavailable");
            now += saveTime;
            pending = value;
        }
        @Override public void clear() {
            events.add("clear");
            if (failClear) throw new IllegalStateException("clear failed");
            pending = null;
        }
        @Override public String snapshot(WatchNfcSession.Path path) {
            events.add("snapshot");
            if (incompleteProfile) throw new WatchNfcSession.ProfileFailure("incomplete");
            if (snapshot == null) throw new IllegalStateException("GET failed");
            return snapshot;
        }
        @Override public long elapsedRealtime() { return now; }
        @Override public String fallbackSnapshot(WatchNfcSession.ProfileFailure reason, String restored) {
            events.add("fallback:" + reason.getMessage());
            assertNull(pending);
            assertEquals(incompleteProfile ? null : snapshot, restored);
            now += probeTime;
            return legacy;
        }
        @Override public void activate(WatchNfcSession.Path path, byte[] uid, Integer sak, String original)
                throws Exception {
            events.add("activate:" + path + (sak != null ? ":sak=" + sak : ""));
            activatedUid = uid;
            assertNotNull(pending);
            assertFalse(pending.active);
            assertEquals(pending.snapshot, original);
            if (stale) throw new WatchNfcSession.BeforeWriteFailure(new Exception("stale"));
            if (rejection != null && path == WatchNfcSession.Path.WATCH_NFC_A) throw rejection;
            if (failActivate) throw new Exception("controller failure");
        }
        @Override public void restore(WatchNfcSession.Pending original) throws Exception {
            events.add("restore:" + original.path);
            if (failRestore) throw new Exception("rollback failure");
        }
    }

    @Test public void failedResumeCheckStopsOnlyTheOriginalSessionAndNextTapWorks() throws Exception {
        for (WatchResumeCheck.Status status : WatchResumeCheck.Status.values()) {
            Fixture f = new Fixture();
            WatchNfcSession session = f.session("fw");
            session.activate("c", UID, WatchNfcSession.Path.OEM, false);
            f.events.clear();
            WatchResumeCheck check = new WatchResumeCheck(7, status, "");
            assertFalse(session.stopIfUnverified(check, 8, "Samsung", () -> fail("stale")));
            assertTrue(f.events.isEmpty());
            if (status == WatchResumeCheck.Status.MATCH) {
                assertFalse(session.stopIfUnverified(check, 7, "Samsung", () -> fail("match")));
                assertTrue(f.pending.active);
                assertTrue(f.events.isEmpty());
            } else {
                assertTrue(session.stopIfUnverified(check, 7, "Samsung", () -> {}));
                assertEquals(List.of("restore:OEM", "clear"), f.events);
                assertNull(f.pending);
                session.activate("c", UID, WatchNfcSession.Path.OEM, false);
                assertTrue(f.pending.active);
            }
        }
    }

    @Test public void unverifiedWithNfcOffOrStopFailureKeepsRecoveryWithoutSelection() throws Exception {
        for (boolean nfcOff : new boolean[]{true, false}) {
            Fixture f = new Fixture();
            WatchNfcSession session = f.session("fw");
            session.activate("c", UID, WatchNfcSession.Path.OEM, false);
            f.events.clear();
            f.failRestore = true;
            WatchResumeCheck check = new WatchResumeCheck(2, WatchResumeCheck.Status.UNVERIFIED, "");
            assertThrows(Exception.class, () -> session.stopIfUnverified(check, 2, "Samsung", () -> {
                if (nfcOff) throw new IllegalStateException("off");
            }));
            assertEquals(!nfcOff, f.events.contains("restore:OEM"));
            assertFalse(f.pending.active);
            assertEquals("c", f.pending.cardId);
            assertEquals("fw", f.pending.firmware);
            f.failRestore = false;
            session.restore();
            assertNull(f.pending);
        }
    }

    @Test public void incompleteProfileTakesFreshRawSnapshotBeforeAnyWrite() throws Exception {
        Fixture f = new Fixture();
        f.incompleteProfile = true;
        f.session("fw").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, false);
        assertEquals(List.of("snapshot", "fallback:incomplete", "save:false", "activate:RAW", "save:true"),
                f.events);
        assertEquals(f.legacy, f.pending.snapshot);
        assertEquals(WatchNfcSession.Path.RAW, f.pending.path);
        f.session("fw").restore();
        assertTrue(f.events.contains("restore:RAW"));
    }

    @Test public void verifiedRollbackPrecedesOneRawAttemptWithOriginalCardAndTimer() throws Exception {
        for (int length : new int[]{4, 7, 10}) {
            Fixture f = new Fixture();
            f.rejection = new WatchNfcSession.ProfileFailure("mismatch");
            byte[] uid = new byte[length];
            uid[length - 1] = 7;
            f.session("fw").activate("c", uid, WatchNfcSession.Path.WATCH_NFC_A, false, "tile", 5000);
            assertEquals(List.of("snapshot", "save:false", "activate:WATCH_NFC_A",
                    "restore:WATCH_NFC_A", "clear", "fallback:mismatch", "save:false", "activate:RAW",
                    "save:true"), f.events);
            assertEquals("c", f.pending.cardId);
            assertEquals(f.legacy, f.pending.snapshot);
            assertEquals(WatchNfcSession.Path.RAW, f.pending.path);
            assertArrayEquals(uid, f.activatedUid);
            assertFalse(f.pending.isDue("tile", 4999));
            assertTrue(f.pending.isDue("tile", 5000));
            f.session("fw").restore();
            assertTrue(f.events.contains("restore:RAW"));
        }
    }

    @Test public void failedFallbackRollsBackOnlyRawAndDoesNotLoop() {
        Fixture f = new Fixture();
        f.incompleteProfile = true;
        f.failActivate = true;
        f.failRestore = true;
        Exception failure = assertThrows(Exception.class,
                () -> f.session("fw").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
        assertEquals("controller failure", failure.getMessage());
        assertEquals("rollback failure", failure.getSuppressed()[0].getMessage());
        assertEquals(List.of("snapshot", "fallback:incomplete", "save:false", "activate:RAW",
                "restore:RAW"), f.events);
        assertEquals(f.legacy, f.pending.snapshot);
        assertFalse(f.pending.active);
    }

    @Test public void rollbackAndClearFailuresBlockRetryAndKeepTheNfcARecord() {
        for (boolean restoreFails : new boolean[]{true, false}) {
            Fixture f = new Fixture();
            f.rejection = new WatchNfcSession.ProfileFailure("rejected");
            f.failRestore = restoreFails;
            f.failClear = !restoreFails;
            Exception failure = assertThrows(WatchNfcSession.ProfileFailure.class,
                    () -> f.session("fw").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
            assertSame(f.rejection, failure);
            assertEquals(1, failure.getSuppressed().length);
            assertFalse(f.events.contains("fallback:rejected"));
            assertEquals(WatchNfcSession.Path.WATCH_NFC_A, f.pending.path);
            assertEquals(f.snapshot, f.pending.snapshot);
        }
    }

    @Test public void storageFailureAndGenericActivationErrorsNeverTriggerFallback() {
        for (int stage = 0; stage < 3; stage++) {
            Fixture f = new Fixture();
            f.failSave = stage == 0;
            f.failActivate = stage == 1;
            f.failActiveSave = stage == 2;
            assertThrows(Exception.class,
                    () -> f.session("fw").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
            assertFalse(f.events.stream().anyMatch(event -> event.startsWith("fallback:")));
            assertEquals(stage != 0, f.events.contains("restore:WATCH_NFC_A"));
            assertNull(f.pending);
        }
    }

    @Test public void missingFallbackSnapshotOrFailedSavePreventsRawWrite() {
        for (boolean failSave : new boolean[]{true, false}) {
            Fixture f = new Fixture();
            f.incompleteProfile = true;
            f.failSave = failSave;
            if (!failSave) f.legacy = "";
            assertThrows(Exception.class,
                    () -> f.session("fw").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
            assertFalse(f.events.contains("activate:RAW"));
            assertNull(f.pending);
        }
    }

    @Test public void expiredTimerBeforeOrDuringFallbackBlocksRawWrite() {
        for (long now : new long[]{0, 5000}) {
            Fixture f = new Fixture();
            f.incompleteProfile = true;
            f.now = now;
            f.probeTime = 5000;
            assertThrows(WatchNfcSession.ProfileFailure.class, () -> f.session("fw").activate(
                    "c", UID, WatchNfcSession.Path.WATCH_NFC_A, true, "tile", 5000));
            assertEquals(now == 0, f.events.contains("fallback:incomplete"));
            assertNull(f.pending);
            assertFalse(f.events.contains("activate:RAW"));
        }
    }

    @Test public void timeoutWhileSavingFallbackClearsRecordWithoutAnyWrite() {
        Fixture f = new Fixture();
        f.incompleteProfile = true;
        f.saveTime = 5000;
        assertThrows(WatchNfcSession.BeforeWriteFailure.class, () -> f.session("fw").activate(
                "c", UID, WatchNfcSession.Path.WATCH_NFC_A, false, "tile", 5000));
        assertEquals(List.of("snapshot", "fallback:incomplete", "save:false", "clear"), f.events);
        assertNull(f.pending);
    }

    @Test public void failedResumeAndInterruptionBlockRetryEvenAfterRestoration() {
        for (boolean interrupted : new boolean[]{true, false}) {
            Fixture f = new Fixture();
            f.rejection = new WatchNfcSession.ProfileFailure("rejected");
            if (!interrupted) f.rejection.addSuppressed(new Exception("resume failed"));
            try {
                if (interrupted) Thread.currentThread().interrupt();
                assertThrows(WatchNfcSession.ProfileFailure.class,
                        () -> f.session("fw").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
                assertEquals(interrupted, Thread.currentThread().isInterrupted());
                assertEquals(List.of("snapshot", "save:false", "activate:WATCH_NFC_A",
                        "restore:WATCH_NFC_A", "clear"), f.events);
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Test public void automaticProfileDoesNotWriteAfterFailedSnapshot() {
        Fixture f = new Fixture();
        f.snapshot = null;
        assertThrows(IllegalStateException.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, true));
        assertNull(f.pending);
        assertEquals(List.of("snapshot"), f.events);
    }

    @Test public void watch7KeepsTheCardUidAndProfileAcrossAllBaselineSizesAndTimers() throws Exception {
        for (int original : new int[]{0, 4, 7, 10}) {
            for (int size : new int[]{4, 7, 10}) {
                Fixture f = new Fixture();
                f.snapshot = f.snapshot.replace("33=;", "33=" + "01".repeat(original) + ";");
                byte[] uid = new byte[size];
                uid[size - 1] = 0x42;
                WatchNfcSession.Path path = WatchActivationPolicy.select(36, true, true, true, true, true);
                f.session("fw").activate("c", uid, path, false, "tile", 5000);
                assertEquals(WatchNfcSession.Path.WATCH_NFC_A, f.pending.path);
                assertArrayEquals(uid, f.activatedUid);
                assertEquals(f.snapshot, f.pending.snapshot);
                assertTrue(f.pending.isDue("tile", 5000));
                f.session("fw").restore();
                assertEquals(List.of("snapshot", "save:false", "activate:WATCH_NFC_A", "save:true",
                        "restore:WATCH_NFC_A", "clear"), f.events);
                assertNull(f.pending);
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

    @Test public void watch7StartsWithoutAnExtraPromptAndRecoversAfterRestart() throws Exception {
        Fixture f = new Fixture();
        f.session("fw1").activate("c", UID, WatchNfcSession.Path.WATCH_NFC_A, false);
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

    @Test public void directExperimentalRawStillRequiresConsentBeforeAnyProbeOrWrite() {
        Fixture f = new Fixture();
        assertThrows(IllegalStateException.class,
                () -> f.session("fw1").activate("c", UID, WatchNfcSession.Path.RAW, false));
        assertThrows(IllegalStateException.class, () -> f.session("fw2").activate("c", UID,
                WatchNfcSession.Path.RAW, WatchActivationPolicy.hasConsent("fw2", "fw1"), "tile", 5000));
        assertTrue(f.events.isEmpty());
    }

    @Test public void automaticWatch7StillNeedsAnIdentifiableFirmwareForRecovery() {
        Fixture f = new Fixture();
        for (String firmware : new String[]{null, "", " ", "unknown"}) {
            assertThrows(IllegalStateException.class, () -> f.session(firmware).activate(
                    "c", UID, WatchNfcSession.Path.WATCH_NFC_A, false));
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

    @Test public void staleStopCannotEndANewerActivationOfTheSameCard() throws Exception {
        Fixture f = new Fixture();
        WatchNfcSession session = f.session("fw1");
        session.activate("card", UID, WatchNfcSession.Path.OEM, false, "tile", 5000);
        f.events.clear();
        assertFalse(session.stopIfCurrent(5, 7, path -> fail("stale")));
        assertFalse(session.stopIfCurrent(-1, -1, path -> fail("missing revision")));
        assertTrue(f.pending.active);
        assertTrue(f.events.isEmpty());
        assertTrue(session.stopIfCurrent(7, 7, path -> f.events.add("checked:" + path)));
        assertEquals(List.of("checked:OEM", "restore:OEM", "clear"), f.events);
        assertNull(f.pending);
        assertFalse(session.stopIfCurrent(7, 7, path -> fail("already stopped")));
    }

    @Test public void unavailableBackgroundStopLeavesTheSnapshotForTheActivity() throws Exception {
        Fixture f = new Fixture();
        WatchNfcSession session = f.session("fw1");
        session.activate("card", UID, WatchNfcSession.Path.RAW, true);
        f.events.clear();
        assertThrows(IllegalStateException.class, () -> session.stopIfCurrent(2, 2,
                path -> { throw new IllegalStateException("foreground only"); }));
        assertTrue(f.events.isEmpty());
        assertEquals(f.snapshot, f.pending.snapshot);
        session.restore();
        assertNull(f.pending);
    }

    @Test public void incompatibleSakDoesNotStopThePreviousCardOrCreateRecovery() throws Exception {
        Fixture f = new Fixture();
        WatchNfcSession session = f.session("fw1");
        WatchUiError.Condition failure = assertThrows(WatchUiError.Condition.class, () ->
                session.activate("b", UID, 0x08, WatchNfcSession.Path.OEM, false, "tile", 5000));
        assertEquals(WatchUiError.SAK_REQUIRES_RAW, failure.kind);
        assertNull(f.pending);
        assertTrue(f.events.isEmpty());
        session.activate("a", UID, WatchNfcSession.Path.OEM, false);
        f.events.clear();
        assertThrows(WatchUiError.Condition.class, () ->
                session.switchCard("b", UID, 0x08, WatchNfcSession.Path.OEM, false));
        assertEquals("a", f.pending.cardId);
        assertTrue(f.pending.active);
        assertTrue(f.events.isEmpty());
    }

    @Test public void watchSakIsRetainedForStopAndFailedRollback() throws Exception {
        for (boolean failure : new boolean[]{true, false}) {
            Fixture f = new Fixture();
            f.failActivate = f.failRestore = failure;
            WatchNfcSession session = f.session("fw1");
            if (failure) {
                assertThrows(Exception.class, () -> session.activate("c", UID, 8,
                        WatchNfcSession.Path.WATCH_NFC_A, false));
            } else {
                session.activate("c", UID, 8, WatchNfcSession.Path.WATCH_NFC_A, false);
            }
            assertEquals(Integer.valueOf(8), f.pending.watchSak);
            assertEquals(!failure, f.pending.active);
            f.failRestore = false;
            f.session("fw1").restore();
            assertNull(f.pending);
        }
    }

    @Test public void customSakIsPassedToBackend() throws Exception {
        Fixture f = new Fixture();
        f.session("fw1").activate("c", UID, 0x20, WatchNfcSession.Path.RAW, true);
        assertEquals(List.of("snapshot", "save:false", "activate:RAW:sak=32", "save:true"), f.events);
    }
}
