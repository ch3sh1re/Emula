package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

final class CardSakSessionChecks {
    private static final String ORIGINAL = "30=04;31=00;32=20;33=08000000;58=74;59=;85=01";
    private static final String REQUESTED = "30=06;31=0C;32=08;33=01020304;58=40;59=;85=00";

    private static final class Controller implements CardSakSession.Port {
        Map<Integer, byte[]> current = new TreeMap<>(RawNciCodec.decodeConfiguration(REQUESTED));
        int stops;

        public LegacyNfcDiagnostics.ProbeResult read(boolean singleResponse) {
            RawOperationReport raw = new RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
            raw.result = "OK";
            return new LegacyNfcDiagnostics.ProbeResult("", "", "", current, raw);
        }

        public void configure(boolean enable, byte[] uid, OemNfcController.EmulationProfile profile,
                byte[] history, OemOperationReport report) {
            if (enable) throw new AssertionError();
            stops++;
            current.put(0x30, new byte[]{profile.bitFrameSdd});
            current.put(0x31, new byte[]{profile.platformConfig});
            current.put(0x32, new byte[]{profile.selInfo});
            current.put(0x33, uid);
            current.put(0x58, new byte[]{profile.rats});
            current.put(0x59, history);
            current.put(0x85, new byte[]{1});
        }
    }

    static void run(Context context) {
        String file = "profile-upgrade-" + UUID.randomUUID();
        SharedPreferences store = context.getSharedPreferences(file, Context.MODE_PRIVATE);
        Controller controller = new Controller();
        try {
            store.edit().putString("original", ORIGINAL).putString("requested", REQUESTED)
                    .putString("firmware", "same-build").putBoolean("disabled", false).commit();
            CardSakSession session = new CardSakSession(store, "same-build",
                    () -> OemNfcController.resolveProfile("samsung", false), controller);
            controller.current.put(0x32, new byte[]{0x24});
            try {
                session.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
                throw new AssertionError("Unexpected controller profile accepted");
            } catch (IllegalStateException expected) {
                if (!session.pending() || controller.stops != 0) throw new AssertionError("Foreign profile changed");
            }
            controller.current = new TreeMap<>(RawNciCodec.decodeConfiguration(REQUESTED));
            session.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            session.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            if (session.pending() || controller.stops != 1
                    || !ORIGINAL.equals(RawNciCodec.encodeConfiguration(controller.current))) {
                throw new AssertionError("Upgrade did not restore the original settings exactly once");
            }
        } catch (Exception failure) {
            throw new AssertionError(failure);
        } finally {
            context.deleteSharedPreferences(file);
        }
    }
}
