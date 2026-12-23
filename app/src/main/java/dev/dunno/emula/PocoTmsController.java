package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.AtomicFile;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.function.Consumer;

/** Uses the permission-checked TMS API on the serialized phone NFC worker. */
final class PocoTmsController implements PocoTmsSession.Journal {
    interface Connector {
        PocoTmsSession.Controller connect(Context context, Consumer<String> notes) throws Exception;
    }

    private final Context context;
    private final SharedPreferences history;
    private final AtomicFile originalFile;
    private final Connector connector;

    PocoTmsController(Context context, Connector connector) {
        this.context = context.getApplicationContext();
        this.connector = connector;
        history = this.context.getSharedPreferences("poco_tms_operations", Context.MODE_PRIVATE);
        originalFile = new AtomicFile(new File(this.context.getNoBackupFilesDir(), "poco-tms-original"));
    }

    boolean hasOriginal() { return originalFile.getBaseFile().isFile(); }

    static boolean keepRaw(boolean lapis, boolean pending, String previous, String firmware) {
        return lapis && (pending || (previous != null && previous.equals(firmware)));
    }

    boolean keepRaw() {
        return keepRaw(PocoTmsClient.lapis(),
                context.getSharedPreferences("legacy_nfc", Context.MODE_PRIVATE).getBoolean("pending_restore", false),
                context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
                        .getString("experimental_raw_fingerprint", null), Build.FINGERPRINT);
    }

    void approveProfileTrial() {
        history.edit().putString("profile_trial_firmware", Build.FINGERPRINT).apply();
    }

    // Save both outcomes: a tester can send one normal report after tapping the card off.
    String operations() {
        OemOperationReport last = OemNfcController.getLastOperationReport();
        boolean justReported = last != null && last.path == OemOperationReport.Path.POCO_TMS_HCE;
        String activation = justReported && last.operation == OemOperationReport.Operation.ACTIVATE
                ? "" : history.getString("activation", "");
        String restore = justReported && last.operation != OemOperationReport.Operation.ACTIVATE
                ? "" : history.getString("restore", "");
        return activation.isEmpty() && restore.isEmpty() ? ""
                : "\n\nSAVED POCO TMS OPERATIONS\n" + activation + (restore.isEmpty() ? "" : "\n" + restore);
    }

    /** Only absence discovered before activation can fall through to the existing selection policy. */
    boolean change(byte[] uid, OemOperationReport.Operation operation) throws Exception {
        if (uid == null && !hasOriginal()) return true;
        OemOperationReport report = new OemOperationReport(operation);
        report.path = OemOperationReport.Path.POCO_TMS_HCE;
        report.profile = "TMS NFC-A";
        try {
            report.stage = "RESOLVE_TMS";
            PocoTmsSession.Controller client = connector.connect(context, report.notes::add);
            PocoTmsSession session = new PocoTmsSession(Build.FINGERPRINT, this, client, report.notes::add);
            if (uid == null) {
                report.stage = "RESTORE";
                session.restore();
                report.result = "ORIGINAL_CONFIG_VERIFIED";
            } else {
                report.uid = uid.clone();
                report.atqa = new byte[] {4, 0};
                report.sak = new byte[] {0x20};
                report.stage = "ACTIVATE";
                boolean trialApproved = Build.FINGERPRINT.equals(history.getString("profile_trial_firmware", null));
                session.activate(PocoTmsConfig.forCard(uid), trialApproved, PocoTmsClient.lapis());
                report.result = "TMS_CONFIG_READBACK_VERIFIED";
            }
            report.stage = "COMPLETE";
            return true;
        } catch (PocoTmsSession.TrialConsentRequired pending) {
            report.stage = "CONFIRM_TMS_PROFILE";
            report.result = "CONFIRMATION_REQUIRED";
            throw pending;
        } catch (PocoTmsSession.UnrecognizedBaseline unknown) {
            report.stage = "CHECK_TMS_BASELINE";
            report.failure = unknown.getMessage();
            throw unknown;
        } catch (PocoTmsClient.Unavailable absent) {
            report.failure = absent.getMessage();
            if (uid != null && !hasOriginal() && "RESOLVE_TMS".equals(report.stage)) return false;
            throw absent;
        } catch (Exception | LinkageError failure) {
            report.failure = failure.getClass().getSimpleName() + ": " + PocoTmsSession.message(failure);
            if (failure.getSuppressed().length != 0) {
                report.rollbackFailure = PocoTmsSession.message(failure.getSuppressed()[0]);
            }
            throw failure;
        } finally {
            OemNfcController.recordOperation(report);
            SharedPreferences.Editor editor = history.edit();
            if (uid != null) editor.remove("restore");
            editor.putString(uid != null ? "activation" : "restore", report.formatDetailed()).apply();
        }
    }

    @Override public PocoTmsSession.Original pending() {
        if (!hasOriginal()) return null;
        try (DataInputStream in = new DataInputStream(originalFile.openRead())) {
            return PocoTmsSession.Original.readFrom(in);
        } catch (IOException error) {
            throw new IllegalStateException("Could not read the recovery record.", error);
        }
    }

    @Override public void save(PocoTmsSession.Original original) {
        FileOutputStream file = null;
        try {
            file = originalFile.startWrite();
            DataOutputStream out = new DataOutputStream(file);
            original.writeTo(out);
            out.flush();
            file.getFD().sync();
            originalFile.finishWrite(file);
        } catch (IOException error) {
            originalFile.failWrite(file);
            throw new IllegalStateException("Could not save the original profile.", error);
        }
        if (!original.equals(pending())) throw new IllegalStateException("Could not verify the saved recovery record.");
    }

    @Override public void clear() {
        originalFile.delete();
        if (hasOriginal()) throw new IllegalStateException("Could not clear the recovery record.");
    }
}
