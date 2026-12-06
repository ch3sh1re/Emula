package dev.dunno.emula;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

final class PocoTmsStorageChecks {
    private static final PocoTmsConfig IDLE = PocoTmsConfig.idle("08000000");

    private static class Controller implements PocoTmsSession.Controller {
        PocoTmsConfig live = IDLE;
        PocoTmsConfig afterStop = IDLE;
        int writes;
        @Override public String modelName() { return "TMS-THN31-03"; }
        @Override public PocoTmsConfig read() { return live; }
        @Override public boolean enable(PocoTmsConfig card) { live = card; writes++; return true; }
        @Override public boolean disable() { live = afterStop; writes++; return true; }
    }

    static void recover(Context target) {
        try {
            File directory = Files.createTempDirectory(target.getCacheDir().toPath(), "tms-test").toFile();
            Context isolated = new ContextWrapper(target) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getNoBackupFilesDir() { return directory; }
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    return target.getSharedPreferences(directory.getName() + "-" + name, mode);
                }
            };
            Controller hardware = new Controller();
            PocoTmsController.Connector connector = (context, notes) -> hardware;
            PocoTmsController first = new PocoTmsController(isolated, connector);
            byte[] uid = {4, 17, 34, 51, 68, 85, 102};
            check(first.change(uid, OemOperationReport.Operation.ACTIVATE), "TMS activation declined");
            check(hardware.live.equals(PocoTmsConfig.forCard(uid)), "Wrong saved card");
            check(first.hasOriginal() && hardware.writes == 1, "Missing activation journal");

            PocoTmsController reopened = new PocoTmsController(isolated, connector);
            check(reopened.change(null, OemOperationReport.Operation.STARTUP_RESTORE), "Cold recovery declined");
            check(hardware.live.equals(IDLE) && hardware.writes == 2 && !first.hasOriginal(), "Cold recovery failed");
            check(reopened.operations().contains("TMS_CONFIG_READBACK_VERIFIED"), "Lost preceding activation evidence");

            // Existing Phone 1.0.44 installations recorded this implicit four-byte demo UID.
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(new File(directory, "poco-tms-original")))) {
                out.writeByte(1);
                out.writeUTF(Build.FINGERPRINT);
                out.writeUTF(IDLE.uid());
                out.writeBoolean(false);
            }
            hardware.live = PocoTmsConfig.forCard(new byte[]{0x45, 0x4d, 0x55, 0x4c});
            reopened.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            check(hardware.live.equals(IDLE) && hardware.writes == 3 && !first.hasOriginal(), "Old recovery failed");

            PocoTmsController absent = new PocoTmsController(isolated, (context, notes) -> {
                throw new PocoTmsClient.Unavailable("No TMS adapter");
            });
            check(!absent.change(uid, OemOperationReport.Operation.ACTIVATE), "Missing TMS masked other routes");
            check(!first.hasOriginal() && hardware.writes == 3, "Unavailable adapter wrote a profile");
            // Exercise the same session.change/preflight entry points as a tap in MainActivity.
            // This branch runs on the hardware-free emulator. Only the test double handles NFC.
            if (android.nfc.NfcAdapter.getDefaultAdapter(target) == null) {
                checkSavedCardTaps(isolated, first, hardware);
            }
            check(directory.delete(), "Recovery journal retained");
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private static void checkSavedCardTaps(Context isolated, PocoTmsController tms, Controller hardware) throws Exception {
        PhoneNfcBackend backend = new PhoneNfcBackend(isolated, new NfcUiContext<>(), tms, context -> null);
        PhoneNfcSession phone = new PhoneNfcSession(backend);
        SavedCard a = CardStore.save(isolated, null, "TMS A", new byte[] {1, 2, 3, 4});
        SavedCard b = CardStore.save(isolated, null, "TMS B", new byte[] {4, 17, 34, 51, 68, 85, 102});
        int writes = hardware.writes;
        try {
            check(backend.preflight(a) == null, "Saved card asked for raw consent");
            phone.change(a.id, false);
            check(a.id.equals(backend.activeId()) && hardware.live.equals(PocoTmsConfig.forCard(a.uid)), "First tap failed");
            phone.initialize();
            check(hardware.writes == writes + 1, "Opening the app reset the active card");
            phone.change(b.id, false);
            check(b.id.equals(backend.activeId()) && hardware.live.equals(PocoTmsConfig.forCard(b.uid)), "Switch failed");
            phone.toggle(b.id);
            check(backend.activeId() == null && !backend.recoveryPending() && hardware.live.equals(IDLE), "Second tap failed");
            check(hardware.writes == writes + 4, "Unexpected number of TMS writes");

            hardware.live = PocoTmsConfig.THN31_03_BASELINE;
            hardware.afterStop = hardware.live;
            try {
                phone.change(b.id, false);
                throw new AssertionError("Trial proceeded before approval");
            } catch (PhoneNfcSession.Failure required) {
                check(required.reason == PhoneNfcSession.Reason.POCO_TRIAL_CONSENT, "Wrong consent path");
            }
            check(hardware.writes == writes + 4 && !backend.recoveryPending(), "Unapproved change");
            tms.approveProfileTrial();
            phone.change(b.id, false);
            check(b.id.equals(backend.activeId()) && hardware.live.equals(PocoTmsConfig.forCard(b.uid)), "Trial card not active");
            check(tms.pending().config().equals(PocoTmsConfig.THN31_03_BASELINE), "Lost initial TMS profile");
            phone.change(null, false);
            check(!backend.recoveryPending() && hardware.live.equals(hardware.afterStop), "Trial Stop failed");
            check(tms.operations().contains("TMS_CONFIG_READBACK_VERIFIED"), "Lost trial activation report");
            check("ORIGINAL_CONFIG_VERIFIED".equals(OemNfcController.getLastOperationReport().result), "Unverified Stop");
        } finally {
            CardSession.clearActiveCard();
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
