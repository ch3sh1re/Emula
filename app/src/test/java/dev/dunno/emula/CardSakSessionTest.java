package dev.dunno.emula;

import org.junit.Test;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

public final class CardSakSessionTest {
    private static final String ORIGINAL = "30=04;31=00;32=20;33=08000000;58=74;59=;85=01";
    private static final Supplier<OemNfcController.EmulationProfile> BASE =
            () -> OemNfcController.resolveProfile("samsung", false);
    private static final SavedCard MANUAL = new SavedCard("test", "Test", new byte[]{1, 2, 3, 4}, null, 8);
    private static final SavedCard AUTO = new SavedCard("auto", "Auto", new byte[]{1, 2, 3, 4});

    private static final class Controller implements CardSakSession.Port {
        Map<Integer, byte[]> current = new TreeMap<>(RawNciCodec.decodeConfiguration(ORIGINAL));
        Integer normalize;
        boolean failedRead;
        boolean rejectEnable;
        boolean keepActive;
        boolean alterHistory;
        int writes;
        int reads;
        int snapshots;
        int driftAt;
        boolean ignoreUid;
        boolean clearUid;
        boolean interruptDisable;
        boolean failRouteActivation;
        boolean failRouteRestore;
        int routesActivated;
        int routesRestored;

        public void activateRoutes(OemOperationReport report) {
            routesActivated++;
            if (failRouteActivation) throw new IllegalStateException("Route activation failed");
        }

        public void restoreRoutes(OemOperationReport report) {
            routesRestored++;
            if (failRouteRestore) throw new IllegalStateException("Route restoration failed");
        }

        public LegacyNfcDiagnostics.ProbeResult read(boolean singleResponse) {
            if (singleResponse) snapshots++;
            if (++reads == driftAt) current.put(0x59, new byte[]{42});
            RawOperationReport raw = new RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
            raw.result = failedRead ? "FAILED" : "OK";
            return new LegacyNfcDiagnostics.ProbeResult("", "", "", current, raw);
        }

        public void configure(boolean enable, byte[] uid, OemNfcController.EmulationProfile profile,
                byte[] history, OemOperationReport report) {
            writes++;
            report.atqa = new byte[] {profile.bitFrameSdd, profile.platformConfig};
            report.sak = new byte[] {profile.selInfo};
            report.uid = uid;
            report.rats = new byte[]{profile.rats};
            if (enable && rejectEnable) {
                report.androidStatus = 2;
                throw new IllegalStateException("OEM service rejected activation");
            }
            report.androidStatus = 0;
            if (!enable && keepActive) return;
            if (!enable && interruptDisable) {
                current.put(0x33, uid);
                throw new IllegalStateException("Service interrupted after restoring UID");
            }
            current.put(0x30, new byte[]{profile.bitFrameSdd});
            current.put(0x31, new byte[]{profile.platformConfig});
            current.put(0x32, new byte[]{enable && normalize != null ? normalize.byteValue() : profile.selInfo});
            if (!enable || !ignoreUid) current.put(0x33, !enable && clearUid ? new byte[0] : uid);
            current.put(0x58, new byte[]{profile.rats});
            if (alterHistory && enable) current.put(0x59, new byte[]{1});
            else if (history != null) current.put(0x59, history);
            current.put(0x85, new byte[]{(byte) (enable ? 0 : 1)});
        }
    }

    @Test public void manualSakReplacesOnlyTheSakOfTheSelectedProfile() throws Exception {
        String[] choice = {NfcProfileOverride.DEFAULT};
        var controller = new Controller();
        var session = new CardSakSession(new InMemorySharedPreferences(), "firmware",
                () -> OemNfcController.applyProfileOverride(BASE.get(), choice[0]), controller);
        String[][] expected = {
                {NfcProfileOverride.DEFAULT, "30=06;31=0C;32=08;33=01020304;58=40;59=;85=00"},
                {NfcProfileOverride.MIFARE_ISO_DEP, "30=04;31=00;32=08;33=01020304;58=40;59=;85=00"},
                {NfcProfileOverride.CTS_TYPE_4A, "30=06;31=0C;32=08;33=01020304;58=40;59=;85=00"}};
        for (String[] profile : expected) {
            choice[0] = profile[0]; // The selection can change while this session object lives.
            session.change(MANUAL, OemOperationReport.Operation.ACTIVATE);
            check(controller.snapshots == 0, "Manual read policy unchanged");
            check(profile[1].equals(RawNciCodec.encodeConfiguration(controller.current)), profile[0]);
            choice[0] = NfcProfileOverride.DEFAULT;
            session.change(null, OemOperationReport.Operation.DEACTIVATE);
            check(ORIGINAL.equals(RawNciCodec.encodeConfiguration(controller.current)), "Restore " + profile[0]);
        }
    }

    @Test public void lockUsesDeviceProfileAndRestoresAfterRestart() throws Exception {
        for (String brand : new String[]{"Google", "Samsung"}) {
            var profile = OemNfcController.resolveProfile(brand, false);
            var store = new InMemorySharedPreferences();
            var controller = new Controller();
            var session = new CardSakSession(store, "firmware", BASE, controller);
            session.activateOnLock(AUTO, profile);
            check(session.pending() && controller.reads == 3, "Two baseline reads and activation");
            check(controller.current.get(0x32)[0] == profile.selInfo, "Automatic profile");
            check(Arrays.equals(AUTO.uid, controller.current.get(0x33)), "Requested UID");
            var restarted = new CardSakSession(store, "firmware", BASE, controller);
            restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            check(!restarted.pending() && controller.writes == 2 && controller.reads == 6, "Verified restore");
            check(controller.snapshots == controller.reads, "All lock checks need one response per sample");
            check(ORIGINAL.equals(RawNciCodec.encodeConfiguration(controller.current)), "Exact profile");
        }
    }

    @Test public void interruptedDisableCannotRepeatOnAPartialProfileAfterRestart() throws Exception {
        var store = new InMemorySharedPreferences();
        var controller = new Controller();
        var session = new CardSakSession(store, "firmware", BASE, controller);
        session.activateOnLock(AUTO, BASE.get());
        controller.interruptDisable = true;
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(null, OemOperationReport.Operation.DEACTIVATE));
        check(store.getBoolean("disabled", false), "Save the attempt before calling Android");
        controller.interruptDisable = false;
        var restarted = new CardSakSession(store, "firmware", BASE, controller);
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE));
        check(controller.writes == 2 && restarted.pending(), "Never disable a partially restored session twice");
        controller.current = RawNciCodec.decodeConfiguration(ORIGINAL);
        int reads = controller.reads;
        restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
        check(!restarted.pending() && controller.writes == 2 && controller.reads == reads + 2, "Read-only recovery");
    }

    @Test public void lockKeepsDeviceTimingAndRestoresRoutesAfterFailure() throws Exception {
        for (String timing : new String[]{"00", "41", "74", "77"}) {
            var controller = new Controller();
            String original = ORIGINAL.replace("58=74", "58=" + timing);
            controller.current = new TreeMap<>(RawNciCodec.decodeConfiguration(original));
            var store = new InMemorySharedPreferences();
            var session = new CardSakSession(store, "firmware", BASE, controller);
            var mifare = OemNfcController.applyProfileOverride(BASE.get(), NfcProfileOverride.MIFARE_ISO_DEP);
            session.activateOnLock(AUTO, mifare);
            check(controller.current.get(0x32)[0] == 0x28 && controller.routesActivated == 1, "MIFARE with routes");
            controller.failRouteRestore = true;
            org.junit.Assert.assertThrows(IllegalStateException.class,
                    () -> session.change(null, OemOperationReport.Operation.DEACTIVATE));
            check(session.onLock() && session.pending(), "Keep journal until routes restored");
            controller.failRouteRestore = false;
            var restarted = new CardSakSession(store, "firmware", BASE, controller);
            restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            check(controller.routesRestored == 2 && controller.writes == 2 && !restarted.pending(), "Only retry routes");
            check(original.equals(RawNciCodec.encodeConfiguration(controller.current)), "Exact baseline with TB1 " + timing);
        }
    }

    @Test public void lockRollsBackWhenHostRoutingFails() {
        var controller = new Controller();
        controller.failRouteActivation = true;
        var session = new CardSakSession(new InMemorySharedPreferences(), "firmware", BASE, controller);
        org.junit.Assert.assertThrows(IllegalStateException.class, () -> session.activateOnLock(AUTO, BASE.get()));
        check(controller.routesRestored == 1 && controller.writes == 2 && !session.pending(), "Routes rolled back");
        check(ORIGINAL.equals(RawNciCodec.encodeConfiguration(controller.current)), "Exact rollback");
    }

    @Test public void androidClearedUidMustReturnEmptyOnTheSameFirmware() throws Exception {
        var store = new InMemorySharedPreferences();
        var controller = new Controller();
        controller.current.put(0x33, new byte[0]);
        controller.current.put(0x58, new byte[]{0});
        controller.clearUid = true;
        var session = new CardSakSession(store, "firmware", BASE, controller);
        session.activateOnLock(AUTO, OemNfcController.resolveProfile("Google", false));
        var afterUpdate = new CardSakSession(store, "updated", BASE, controller);
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> afterUpdate.change(null, OemOperationReport.Operation.STARTUP_RESTORE));
        check(afterUpdate.pending() && controller.writes == 1, "Never replay the original across firmware");
        session.change(null, OemOperationReport.Operation.DEACTIVATE);
        check(controller.current.get(0x33).length == 0 && !session.pending(), "Verify the empty UID");
    }

    @Test public void lockRejectsDriftBeforeAnyWrite() {
        for (int read : new int[]{1, 2}) {
            var controller = new Controller();
            controller.driftAt = read;
            var session = new CardSakSession(new InMemorySharedPreferences(), "firmware", BASE, controller);
            org.junit.Assert.assertThrows(IllegalStateException.class, () -> session.activateOnLock(AUTO, BASE.get()));
            check(controller.writes == 0 && !session.pending(), "Never adopt an unverified profile");
        }
    }

    @Test public void lockRejectsSuccessWithUnchangedUid() {
        var controller = new Controller();
        controller.ignoreUid = true;
        var session = new CardSakSession(new InMemorySharedPreferences(), "firmware", BASE, controller);
        org.junit.Assert.assertThrows(IllegalStateException.class, () -> session.activateOnLock(AUTO, BASE.get()));
        check(!session.pending() && controller.writes == 2, "Unconfirmed UID must roll back");
    }

    @Test public void lockRetryMustStillOwnTheEntireActiveProfile() throws Exception {
        var controller = new Controller();
        var session = new CardSakSession(new InMemorySharedPreferences(), "firmware", BASE, controller);
        session.activateOnLock(AUTO, BASE.get());
        controller.keepActive = true;
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(null, OemOperationReport.Operation.DEACTIVATE));
        controller.keepActive = false;
        controller.current.put(0x33, new byte[]{8, 0, 0, 0});
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(null, OemOperationReport.Operation.STARTUP_RESTORE));
        check(controller.writes == 2 && session.pending(), "Partial match cannot repeat disable");
        controller.current.put(0x33, AUTO.uid.clone());
        session.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
        check(controller.writes == 3 && !session.pending(), "Verified retry");
    }

    @Test public void lockKeepsSnapshotWhenSecondRestoreReadDrifts() throws Exception {
        var controller = new Controller();
        var session = new CardSakSession(new InMemorySharedPreferences(), "firmware", BASE, controller);
        session.activateOnLock(AUTO, BASE.get());
        controller.driftAt = 6;
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(null, OemOperationReport.Operation.DEACTIVATE));
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(null, OemOperationReport.Operation.STARTUP_RESTORE));
        check(controller.writes == 2 && session.pending(), "Do not touch another profile");
    }

    @Test public void normalizedThirdSakRestoresTheExactOriginal() {
        var store = new InMemorySharedPreferences();
        var controller = new Controller();
        controller.current.put(0x32, new byte[]{0x28});
        controller.normalize = 0x20;
        var session = new CardSakSession(store, "firmware", BASE, controller);
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(MANUAL, OemOperationReport.Operation.ACTIVATE));
        check(Boolean.TRUE.equals(OemNfcController.getLastOperationReport().rollbackSucceeded), "Rollback");
        check(!session.pending() && controller.writes == 2, "One activation and one restore");
        check(ORIGINAL.replace("32=20", "32=28").equals(RawNciCodec.encodeConfiguration(controller.current)),
                "A normalized SAK must not replace the original");
    }

    @Test public void retryOnlyAcceptsTheExactObservedProfile() throws Exception {
        var store = new InMemorySharedPreferences();
        var controller = new Controller();
        controller.current.put(0x32, new byte[]{0x28});
        controller.normalize = 0x20;
        controller.keepActive = true;
        var session = new CardSakSession(store, "firmware", BASE, controller);
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(MANUAL, OemOperationReport.Operation.ACTIVATE));
        check(session.pending() && controller.writes == 2, "Unverified rollback is pending");
        var restarted = new CardSakSession(store, "firmware", BASE, controller);
        controller.keepActive = false;
        controller.current.put(0x32, new byte[]{0x24});
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE));
        controller.current.put(0x32, new byte[]{0x20});
        controller.current.put(0x33, new byte[]{8, 0, 0, 0});
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE));
        check(controller.writes == 2 && restarted.pending(), "Never adopt a foreign profile on restart");
        controller.current.put(0x33, MANUAL.uid.clone());
        restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
        check(controller.writes == 3 && !restarted.pending(), "Exact readback allows a retry");
    }

    @Test public void emptyUidIsRejectedBeforeWritingAndOldRecoveryNeedsAnExactMatch() throws Exception {
        var store = new InMemorySharedPreferences();
        var controller = new Controller();
        controller.current.put(0x33, new byte[0]);
        var session = new CardSakSession(store, "firmware", BASE, controller);
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(MANUAL, OemOperationReport.Operation.ACTIVATE));
        check(!session.pending() && controller.writes == 0, "Empty UID cannot be restored by a placeholder");
        store.edit().putString("firmware", "firmware").putString("original", ORIGINAL.replace("08000000", ""))
                .putString("requested", "30=06;31=0C;32=08;33=01020304;58=40;59=;85=00")
                .putBoolean("disabled", true).commit();
        controller.current.put(0x33, new byte[4]);
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> session.change(null, OemOperationReport.Operation.STARTUP_RESTORE));
        check(session.pending() && controller.writes == 0, "Zeros are not an empty UID");
        controller.current.put(0x33, new byte[0]);
        session.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
        check(!session.pending() && controller.writes == 0, "Verified original needs no further write");
    }

    @Test public void verifyActivationRollbackAndRecovery() throws Exception {
        SharedPreferences store = new InMemorySharedPreferences();
        Controller controller = new Controller();
        CardSakSession session = new CardSakSession(store, "firmware", BASE, controller);
        SavedCard card = new SavedCard("four", "Four bytes", new byte[]{0x12, 0x34, 0x56, 0x78}, null, 0x08);
        session.change(card, OemOperationReport.Operation.ACTIVATE);
        check(session.pending() && controller.current.get(0x32)[0] == 0x08
                && Arrays.equals(controller.current.get(0x33), card.uid), "Custom 08 with the saved UID");
        check("MATCH".equals(OemNfcController.getLastOperationReport().androidReadbackStatus), "Controller match");
        CardSakSession foreign = new CardSakSession(store, "other firmware", BASE, controller);
        try {
            foreign.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            throw new AssertionError("Cross-firmware write allowed");
        } catch (IllegalStateException expected) { check(controller.writes == 1, "Firmware check before write"); }
        CardSakSession restarted = new CardSakSession(store, "firmware", BASE, controller);
        restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
        check(!session.pending() && ORIGINAL.equals(RawNciCodec.encodeConfiguration(controller.current)), "Exact recovery");

        for (SavedCard longer : new SavedCard[]{
                new SavedCard("seven", "Seven bytes", new byte[]{1, 2, 3, 4, 5, 6, 7}, null, 0xFE),
                new SavedCard("ten", "Ten bytes", new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, null, 0xFF)}) {
            session.change(longer, OemOperationReport.Operation.ACTIVATE);
            check(Arrays.equals(controller.current.get(0x33), longer.uid)
                            && (controller.current.get(0x32)[0] & 0xFF) == longer.sak,
                    "Full UID and unsigned SAK must reach the controller together");
            session.change(null, OemOperationReport.Operation.DEACTIVATE);
            check(!session.pending() && ORIGINAL.equals(RawNciCodec.encodeConfiguration(controller.current)),
                    "Manual Stop must restore the original settings");
        }
        controller.rejectEnable = true;
        try {
            session.change(card, OemOperationReport.Operation.ACTIVATE);
            throw new AssertionError("OEM rejection accepted");
        } catch (IllegalStateException expected) {
            OemOperationReport report = OemNfcController.getLastOperationReport();
            check(report.androidStatus == 2 && Boolean.TRUE.equals(report.rollbackSucceeded) && !session.pending(),
                    "Preserve the rejected service status and restore the saved profile");
        }
        controller.rejectEnable = false;
        controller.alterHistory = true;
        try {
            session.change(card, OemOperationReport.Operation.ACTIVATE);
            throw new AssertionError("Unexpected historical bytes accepted");
        } catch (IllegalStateException expected) {
            check(session.pending() && expected.getMessage().contains("SAK matched"), "Verify all seven fields");
        }
        controller.alterHistory = false;
        controller.current.put(0x59, new byte[0]);
        session.change(null, OemOperationReport.Operation.DEACTIVATE);
        controller.normalize = 0x20;
        try {
            session.change(card, OemOperationReport.Operation.ACTIVATE);
            throw new AssertionError("Normalized byte accepted");
        } catch (IllegalStateException expected) {
            OemOperationReport report = OemNfcController.getLastOperationReport();
            check(report.failure.contains("0x08") && report.failure.contains("0x20"), "Requested and observed SAK");
            check(Boolean.TRUE.equals(report.rollbackSucceeded) && !session.pending(), "Rollback");
        }
        controller.keepActive = true;
        try {
            session.change(card, OemOperationReport.Operation.ACTIVATE);
            throw new AssertionError("Incomplete restoration discarded");
        } catch (IllegalStateException expected) {
            check(session.pending() && Boolean.FALSE.equals(OemNfcController.getLastOperationReport().rollbackSucceeded),
                    "Retain failed restore");
        }
        int before = controller.writes;
        controller.current.put(0x33, new byte[]{1, 2, 3, 5});
        try {
            session.change(null, OemOperationReport.Operation.DEACTIVATE);
            throw new AssertionError("Foreign profile overwritten");
        } catch (IllegalStateException expected) { check(controller.writes == before, "Foreign profile"); }
        controller.current = new TreeMap<>(RawNciCodec.decodeConfiguration(ORIGINAL));
        session.change(null, OemOperationReport.Operation.DEACTIVATE);
        check(!session.pending() && controller.writes == before, "Rechecked acknowledged Stop");
        controller.failedRead = true;
        try {
            session.change(card, OemOperationReport.Operation.ACTIVATE);
            throw new AssertionError("Failed read allowed activation");
        } catch (IllegalStateException expected) { check(controller.writes == before, "Read before write"); }
    }

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
