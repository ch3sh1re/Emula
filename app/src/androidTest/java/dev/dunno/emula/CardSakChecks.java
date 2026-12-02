package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

final class CardSakChecks {
    private static final String ORIGINAL = "30=04;31=00;32=20;33=08000000;58=74;59=;85=01";
    private static final OemNfcController.EmulationProfile BASE = OemNfcController.resolveProfile("Google", false);

    private static final class Controller implements CardSakSession.Port {
        Map<Integer, byte[]> current = new TreeMap<>(RawNciCodec.decodeConfiguration(ORIGINAL));
        Integer normalize;
        boolean failedRead;
        boolean keepActive;
        boolean alterHistory;
        int writes;

        public LegacyNfcDiagnostics.ProbeResult read() {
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
            report.androidStatus = 0;
            if (!enable && keepActive) return;
            current.put(0x30, new byte[]{profile.bitFrameSdd});
            current.put(0x31, new byte[]{profile.platformConfig});
            current.put(0x32, new byte[]{enable && normalize != null ? normalize.byteValue() : profile.selInfo});
            current.put(0x33, uid);
            current.put(0x58, new byte[]{profile.rats});
            current.put(0x59, alterHistory && enable ? new byte[]{1} : history);
            current.put(0x85, new byte[]{(byte) (enable ? 0 : 1)});
        }
    }

    static void run(Context context) {
        String file = "test_card_sak_" + UUID.randomUUID();
        SharedPreferences store = context.getSharedPreferences(file, Context.MODE_PRIVATE);
        Controller controller = new Controller();
        CardSakSession session = new CardSakSession(store, "firmware", BASE, controller);
        SavedCard card = new SavedCard("s", "Sample", CardSak.testUid(), null, 0xFE);
        try {
            SavedCard reference = new SavedCard("r", "Reference", new byte[]{1, 2, 3, 4}, null, 0x2A);
            try {
                session.change(reference, OemOperationReport.Operation.ACTIVATE);
                throw new AssertionError("Reference-only SAK reached the controller");
            } catch (IllegalArgumentException expected) {
                check(controller.writes == 0 && !session.pending(), "Reject before changing any NFC state");
            }
            session.change(card, OemOperationReport.Operation.ACTIVATE);
            check(session.pending() && (controller.current.get(0x32)[0] & 255) == 0xFE, "Unsigned byte");
            check("MATCH".equals(OemNfcController.getLastOperationReport().androidReadbackStatus), "Controller match");
            CardSakSession foreign = new CardSakSession(store, "other firmware", BASE, controller);
            try {
                foreign.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
                throw new AssertionError("Cross-firmware write allowed");
            } catch (IllegalStateException expected) { check(controller.writes == 1, "Firmware check before write"); }
            CardSakSession restarted = new CardSakSession(store, "firmware", BASE, controller);
            restarted.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            check(!session.pending() && ORIGINAL.equals(RawNciCodec.encodeConfiguration(controller.current)), "Exact recovery");

            controller.alterHistory = true;
            try {
                session.change(card, OemOperationReport.Operation.ACTIVATE);
                throw new AssertionError("Unexpected historical bytes accepted");
            } catch (IllegalStateException expected) {
                check(!session.pending() && expected.getMessage().contains("SAK matched"), "Verify all seven fields");
            }
            controller.alterHistory = false;
            controller.normalize = 0x20;
            try {
                session.change(card, OemOperationReport.Operation.ACTIVATE);
                throw new AssertionError("Normalized byte accepted");
            } catch (IllegalStateException expected) {
                OemOperationReport report = OemNfcController.getLastOperationReport();
                check(report.failure.contains("0xFE") && report.failure.contains("0x20"), "Requested and observed SAK");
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
        } catch (Exception failure) {
            throw new AssertionError(failure);
        } finally {
            context.deleteSharedPreferences(file);
        }
    }

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
