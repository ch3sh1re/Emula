package dev.dunno.emula;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.File;
import java.nio.file.Files;

final class PocoTmsStorageChecks {
    static void recover(Context target) {
        try {
            File directory = Files.createTempDirectory(target.getCacheDir().toPath(), "tms-test").toFile();
            Context isolated = new ContextWrapper(target) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getNoBackupFilesDir() { return directory; }
            };
            PocoTmsTrial first = new PocoTmsTrial(isolated);
            PocoTmsConfig original = PocoTmsConfig.idle("08000000");
            PocoTmsSession.Original saved = new PocoTmsSession.Original("firmware", original, false);
            first.save(saved);
            PocoTmsTrial reopened = new PocoTmsTrial(isolated);
            if (reopened.active() || !saved.equals(reopened.pending())) throw new AssertionError("Lost TMS original");
            PocoTmsSession.Controller controller = new PocoTmsSession.Controller() {
                boolean disabled;
                @Override public PocoTmsConfig read() { return disabled ? original : PocoTmsConfig.TEST; }
                @Override public boolean enableTest() { throw new AssertionError("Unexpected enable"); }
                @Override public boolean disableTest() { disabled = true; return true; }
            };
            new PocoTmsSession("firmware", reopened, controller, ignored -> {}).restore();
            if (first.hasOriginal() || !directory.delete()) throw new AssertionError("Recovery record still present");
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }
}
