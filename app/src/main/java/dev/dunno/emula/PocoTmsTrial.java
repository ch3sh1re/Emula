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
import java.time.Instant;

/** Owns the phone field test's durable recovery record. NFC operations run on PhoneNfcRuntime's worker. */
final class PocoTmsTrial implements PocoTmsSession.Journal {
    enum Action { CHECK, START, STOP }

    private final Context context;
    private final SharedPreferences prefs;
    private final AtomicFile originalFile;
    private volatile boolean active;

    PocoTmsTrial(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("poco_tms_test", Context.MODE_PRIVATE);
        originalFile = new AtomicFile(new File(this.context.getNoBackupFilesDir(), "poco-tms-original"));
    }

    boolean active() { return active; }
    void adapterOff() { active = false; }
    boolean hasOriginal() { return originalFile.getBaseFile().isFile(); }
    boolean hasReport() { return prefs.contains("log"); }

    String status() {
        if (active) return context.getString(R.string.poco_tms_active);
        String last = prefs.getString("status", context.getString(R.string.poco_tms_ready));
        return hasOriginal() ? last + "\n" + context.getString(R.string.poco_tms_pending) : last;
    }

    String report() {
        return "POCO TMS TEST\nEmula " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                + Build.FINGERPRINT + "\nExpected UID · " + PocoTmsConfig.TEST.displayUid() + "\n" + prefs.getString("log", "");
    }

    void run(Action action, boolean confirmed) throws Exception {
        if (action == Action.STOP && !hasOriginal()) return;
        log(Instant.now() + " · " + action);
        try {
            PocoTmsClient client = PocoTmsClient.connect(context, this::log);
            PocoTmsSession session = new PocoTmsSession(Build.FINGERPRINT, this, client, this::log);
            String result;
            switch (action) {
                case CHECK -> {
                    session.check();
                    result = "TMS check passed. The controller reports its default NFC-A profile.";
                }
                case START -> {
                    session.start(confirmed);
                    active = true;
                    result = "Controller readback matches the test UID.";
                }
                case STOP -> {
                    active = false;
                    session.restore();
                    result = "Original controller settings restored.";
                }
                default -> throw new AssertionError(action);
            }
            result(result);
        } catch (Exception | LinkageError failure) {
            active = false;
            result(action + " failed · " + failure.getClass().getSimpleName() + " · " + PocoTmsSession.message(failure));
            throw failure;
        }
    }

    private void result(String text) {
        log(text);
        prefs.edit().putString("status", text).apply();
    }

    private void log(String line) {
        String previous = prefs.getString("log", "");
        String next = previous + line + "\n";
        if (next.length() > 9000) next = next.substring(next.indexOf('\n', next.length() - 8000) + 1);
        prefs.edit().putString("log", next).apply();
    }

    @Override public PocoTmsSession.Original pending() {
        if (!hasOriginal()) return null;
        try (DataInputStream in = new DataInputStream(originalFile.openRead())) {
            if (in.readUnsignedByte() != 1) throw new IOException("Unknown recovery version");
            PocoTmsSession.Original entry = new PocoTmsSession.Original(in.readUTF(),
                    PocoTmsConfig.idle(in.readUTF()), in.readBoolean());
            if (in.read() != -1) throw new IOException("Unexpected recovery data");
            return entry;
        } catch (IOException error) {
            throw new IllegalStateException("Could not read the recovery record.", error);
        }
    }

    @Override public void save(PocoTmsSession.Original original) {
        FileOutputStream file = null;
        try {
            file = originalFile.startWrite();
            DataOutputStream out = new DataOutputStream(file);
            out.writeByte(1);
            out.writeUTF(original.firmware());
            out.writeUTF(original.config().uid());
            out.writeBoolean(original.disableAcknowledged());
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
