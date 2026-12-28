package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;
import android.os.Build;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.Callable;

/**
 * Samsung Android 16+ (One UI 8.0+) devices can configure default NFC-A / ISO-DEP listen routes
 * to eSE in vendor config. When the routing API reports non-DH routes, switch listen traffic to
 * Device Host (DH) during an active card session and restore the saved routing baseline on stop,
 * rollback, or startup recovery. Devices already routed to DH are left untouched.
 */
final class SamsungHostRouting {
    static final String PREFS = "samsung_host_routing";
    static final int MIN_SDK_INT = 36;
    static final int ROUTE_UNCHANGED = -1;
    static final int ROUTE_DH = 0;
    static final int COMMIT_STATUS_OK = 0;
    private static final int ONE_UI_8_5 = 170500;

    private SamsungHostRouting() {}

    static boolean targets(int sdkInt, String manufacturer, boolean watch) {
        return sdkInt >= MIN_SDK_INT
                && "samsung".equalsIgnoreCase(manufacturer)
                && !watch;
    }

    static boolean targets(Context context) {
        return targets(Build.VERSION.SDK_INT, Build.MANUFACTURER,
                context.getPackageManager().hasSystemFeature("android.hardware.type.watch"));
    }

    static boolean hasPendingRestore(Context context) {
        return prefs(context).getBoolean("pending", false);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static final class Routes {
        final int defaultRoute;
        final int isoDepRoute;
        final int offHostRoute;

        Routes(int defaultRoute, int isoDepRoute, int offHostRoute) {
            this.defaultRoute = defaultRoute;
            this.isoDepRoute = isoDepRoute;
            this.offHostRoute = offHostRoute;
        }

        boolean isAllDh() {
            return defaultRoute == ROUTE_DH
                    && isoDepRoute == ROUTE_DH
                    && offHostRoute == ROUTE_DH;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Routes)) return false;
            Routes that = (Routes) other;
            return defaultRoute == that.defaultRoute
                    && isoDepRoute == that.isoDepRoute
                    && offHostRoute == that.offHostRoute;
        }

        @Override
        public int hashCode() {
            return (defaultRoute * 31 + isoDepRoute) * 31 + offHostRoute;
        }

        @Override
        public String toString() {
            return "default=" + defaultRoute
                    + ",isoDep=" + isoDepRoute
                    + ",offHost=" + offHostRoute;
        }
    }

    private static final Routes DH = new Routes(ROUTE_DH, ROUTE_DH, ROUTE_DH);

    static final class SavedRecord {
        final String fingerprint;
        final Integer defaultRoute;
        final Integer isoDepRoute;
        final Integer offHostRoute;

        SavedRecord(String fingerprint, Integer defaultRoute,
                Integer isoDepRoute, Integer offHostRoute) {
            this.fingerprint = fingerprint;
            this.defaultRoute = defaultRoute;
            this.isoDepRoute = isoDepRoute;
            this.offHostRoute = offHostRoute;
        }

        boolean hasAllRoutes() {
            return defaultRoute != null && isoDepRoute != null && offHostRoute != null;
        }

        Routes toRoutes() {
            return new Routes(defaultRoute, isoDepRoute, offHostRoute);
        }
    }

    interface Gateway {
        Routes readRoutes() throws Exception;
        void writeRoutes(int protocol, int technology, int emptyAid, int systemCode) throws Exception;
        int commitRouting() throws Exception;
        boolean writeReportsCommit();
    }

    /**
     * On One UI 8.5 overwriteRoutingTable waits for the controller commit and throws unless its
     * status is 0. There, forceRoutingTableCommit returns 1 whenever no routing change is waiting,
     * even if its own commit worked. Earlier releases return the controller status from it, so
     * status 1 is a failure.
     */
    static boolean writeReportsCommit(int semPlatform) {
        return semPlatform >= ONE_UI_8_5;
    }

    interface Store {
        boolean isPending();
        SavedRecord loadRecord();
        void saveBaseline(Routes routes, String fingerprint);
        void clear();
    }

    interface ReportSink {
        void addNote(String note);
        void setStage(String stage);
        String getResult();
        void setResult(String result);
    }

    private static ReportSink sinkOf(RawOperationReport report) {
        if (report == null) return null;
        return new ReportSink() {
            @Override public void addNote(String note) { report.notes.add(note); }
            @Override public void setStage(String stage) { report.stage = stage; }
            @Override public String getResult() { return report.result; }
            @Override public void setResult(String result) { report.result = result; }
        };
    }

    private static ReportSink sinkOf(OemOperationReport report) {
        if (report == null) return null;
        return new ReportSink() {
            @Override public void addNote(String note) { report.notes.add(note); }
            @Override public void setStage(String stage) { report.stage = stage; }
            @Override public String getResult() { return report.result; }
            @Override public void setResult(String result) { report.result = result; }
        };
    }

    static void activate(Context context, NfcAdapter adapter, RawOperationReport report)
            throws Exception {
        activateInternal(context, adapter, sinkOf(report));
    }

    static void activate(Context context, NfcAdapter adapter, OemOperationReport report)
            throws Exception {
        activateInternal(context, adapter, sinkOf(report));
    }

    private static void activateInternal(Context context, NfcAdapter adapter, ReportSink sink)
            throws Exception {
        if (!targets(context)) return;
        Gateway gateway = AndroidGateway.resolve(adapter);
        if (gateway == null) {
            if (sink != null) {
                sink.addNote("Samsung host routing: NfcOemExtension routing API unavailable");
            }
            return;
        }
        activate(gateway, new PrefsStore(prefs(context)), Build.FINGERPRINT, sink);
    }

    static void activate(Gateway gateway, Store store, String currentFingerprint,
            RawOperationReport report) throws Exception {
        activate(gateway, store, currentFingerprint, sinkOf(report));
    }

    static void activate(Gateway gateway, Store store, String currentFingerprint,
            OemOperationReport report) throws Exception {
        activate(gateway, store, currentFingerprint, sinkOf(report));
    }

    private static void activate(Gateway gateway, Store store, String currentFingerprint,
            ReportSink sink) throws Exception {
        Routes current = gateway.readRoutes();
        if (!store.isPending()) {
            if (current.isAllDh()) {
                if (sink != null) {
                    sink.addNote("Samsung host routing already on DH (" + current + ")");
                }
                return;
            }
            store.saveBaseline(current, currentFingerprint);
        } else {
            validateRecord(store.loadRecord(), currentFingerprint, sink, "activation");
        }
        if (!current.isAllDh()) {
            String commit = commitRoutes(gateway, DH, "on activation");
            Routes after = gateway.readRoutes();
            if (sink != null) {
                sink.addNote("Samsung host routing switched " + current + " -> " + after
                        + " (" + commit + ")");
            }
            if (!after.isAllDh()) {
                throw new IllegalStateException(
                        "Samsung host routing did not switch to DH (actual " + after + ")");
            }
        } else if (sink != null) {
            sink.addNote("Samsung host routing retained on DH (" + current + ")");
        }
    }

    static void verifyAfterResume(Context context, NfcAdapter adapter, RawOperationReport report)
            throws Exception {
        if (!targets(context) || !hasPendingRestore(context)) return;
        Gateway gateway = AndroidGateway.resolve(adapter);
        if (gateway == null) return;
        verifyAfterResume(gateway, report);
    }

    static void verifyAfterResume(Gateway gateway, RawOperationReport report) throws Exception {
        ReportSink sink = sinkOf(report);
        Routes current = gateway.readRoutes();
        if (!current.isAllDh()) {
            String commit = commitRoutes(gateway, DH, "after resume");
            Routes reapplied = gateway.readRoutes();
            if (sink != null) {
                sink.addNote("Samsung host routing reapplied after resume -> "
                        + reapplied + " (" + commit + ")");
            }
            if (!reapplied.isAllDh()) {
                throw new IllegalStateException(
                        "Samsung host routing did not reapply DH after resume (actual "
                                + reapplied + ")");
            }
        } else if (sink != null) {
            sink.addNote("Samsung host routing verified after resume (" + current + ")");
        }
    }

    static <T> T restore(Context context, NfcAdapter adapter, RawOperationReport report,
            Callable<T> restoreController) throws Exception {
        return restoreInternal(context, adapter, sinkOf(report), restoreController);
    }

    static <T> T restore(Context context, NfcAdapter adapter, OemOperationReport report,
            Callable<T> restoreController) throws Exception {
        return restoreInternal(context, adapter, sinkOf(report), restoreController);
    }

    private static <T> T restoreInternal(Context context, NfcAdapter adapter, ReportSink sink,
            Callable<T> restoreController) throws Exception {
        if (!hasPendingRestore(context)) return restoreController.call();
        Gateway gateway = AndroidGateway.resolve(adapter);
        if (gateway == null) {
            throw new IllegalStateException("Samsung NfcOemExtension routing API unavailable for restore");
        }
        return restore(gateway, new PrefsStore(prefs(context)), Build.FINGERPRINT, sink,
                restoreController);
    }

    static <T> T restore(Gateway gateway, Store store, String currentFingerprint,
            RawOperationReport report, Callable<T> restoreController) throws Exception {
        return restore(gateway, store, currentFingerprint, sinkOf(report), restoreController);
    }

    static <T> T restore(Gateway gateway, Store store, String currentFingerprint,
            OemOperationReport report, Callable<T> restoreController) throws Exception {
        return restore(gateway, store, currentFingerprint, sinkOf(report), restoreController);
    }

    private static <T> T restore(Gateway gateway, Store store, String currentFingerprint,
            ReportSink sink, Callable<T> restoreController) throws Exception {
        if (!store.isPending()) return restoreController.call();
        if (sink != null) sink.setStage("CHECK_SAVED_SAMSUNG_ROUTES");
        SavedRecord record = store.loadRecord();
        // After an update the saved routes may only be compared, never written.
        boolean updated = record != null && record.hasAllRoutes()
                && identifiesFirmware(record.fingerprint) && identifiesFirmware(currentFingerprint)
                && !currentFingerprint.equals(record.fingerprint)
                && record.toRoutes().equals(gateway.readRoutes());
        Routes baseline = updated ? record.toRoutes()
                : validateRecord(record, currentFingerprint, sink, "restore");
        T result = restoreController.call();
        String controllerResult = sink == null ? null : sink.getResult();
        if (sink != null) {
            sink.setStage(updated ? "VERIFY_SAMSUNG_ROUTES" : "RESTORE_SAMSUNG_ROUTES");
            sink.setResult(null);
        }
        // Matching routes may only be staged from a failed commit, so always write them again.
        String commit = updated ? null : commitRoutes(gateway, baseline, "on restore");
        Routes restored = gateway.readRoutes();
        if (sink != null) {
            sink.addNote(updated ? "Samsung host routing after firmware update: " + restored
                    : "Samsung host routing restored " + restored + " (" + commit + ")");
        }
        if (!baseline.equals(restored)) {
            throw new IllegalStateException("Samsung host routing did not restore to " + baseline
                    + " (actual " + restored + ")");
        }
        store.clear();
        if (sink != null) {
            sink.setResult(controllerResult);
            sink.setStage("COMPLETE");
        }
        return result;
    }

    private static boolean identifiesFirmware(String fingerprint) {
        return fingerprint != null && !fingerprint.isBlank()
                && !"unknown".equalsIgnoreCase(fingerprint.strip());
    }

    /**
     * Returns only with evidence of a controller commit. getRoutingStatus cannot provide it:
     * the service updates those values before it commits them.
     */
    private static String commitRoutes(Gateway gateway, Routes target, String phase)
            throws Exception {
        gateway.writeRoutes(target.isoDepRoute, target.offHostRoute,
                target.defaultRoute, ROUTE_UNCHANGED);
        if (gateway.writeReportsCommit()) return "committed by overwriteRoutingTable";
        int status = gateway.commitRouting();
        if (status != COMMIT_STATUS_OK) {
            throw new IllegalStateException(
                    "Samsung host routing commit failed " + phase + " (commit=" + status + ")");
        }
        return "commit=" + status;
    }

    private static Routes validateRecord(SavedRecord record, String currentFingerprint,
            ReportSink sink, String phase) {
        if (record == null) {
            if (sink != null) {
                sink.addNote("Samsung host routing " + phase
                        + " skipped: saved routing record unavailable");
            }
            throw new IllegalStateException(
                    "Saved Samsung routing baseline is unavailable; recovery left pending");
        }
        if (!identifiesFirmware(currentFingerprint) || !identifiesFirmware(record.fingerprint)) {
            if (sink != null) {
                sink.addNote("Samsung host routing " + phase
                        + " skipped: saved or current firmware fingerprint unavailable");
            }
            throw new IllegalStateException(
                    "Cannot identify Samsung firmware build; recovery left pending");
        }
        if (!currentFingerprint.equals(record.fingerprint)) {
            if (sink != null) {
                sink.addNote("Samsung host routing " + phase
                        + " skipped: saved firmware fingerprint does not match current firmware");
            }
            throw new IllegalStateException(
                    "Saved Samsung routing baseline belongs to a different firmware build; "
                            + "recovery left pending");
        }
        if (!record.hasAllRoutes()) {
            if (sink != null) {
                sink.addNote("Samsung host routing " + phase
                        + " skipped: saved routing baseline is incomplete");
            }
            throw new IllegalStateException(
                    "Saved Samsung routing baseline is incomplete; recovery left pending");
        }
        return record.toRoutes();
    }

    static final class PrefsStore implements Store {
        private final SharedPreferences preferences;

        PrefsStore(SharedPreferences preferences) {
            this.preferences = preferences;
        }

        @Override
        public boolean isPending() {
            return preferences.getBoolean("pending", false);
        }

        @Override
        public SavedRecord loadRecord() {
            if (!isPending()) return null;
            String fingerprint = preferences.getString("fingerprint", null);
            Integer defaultRoute = preferences.contains("default_route")
                    ? preferences.getInt("default_route", 0) : null;
            Integer isoDepRoute = preferences.contains("isodep_route")
                    ? preferences.getInt("isodep_route", 0) : null;
            Integer offHostRoute = preferences.contains("offhost_route")
                    ? preferences.getInt("offhost_route", 0) : null;
            return new SavedRecord(fingerprint, defaultRoute, isoDepRoute, offHostRoute);
        }

        @Override
        public void saveBaseline(Routes routes, String fingerprint) {
            if (!identifiesFirmware(fingerprint)) {
                throw new IllegalStateException("Firmware fingerprint unavailable for Samsung routing baseline");
            }
            boolean ok = preferences.edit()
                    .putBoolean("pending", true)
                    .putString("fingerprint", fingerprint)
                    .putInt("default_route", routes.defaultRoute)
                    .putInt("isodep_route", routes.isoDepRoute)
                    .putInt("offhost_route", routes.offHostRoute)
                    .commit();
            if (!ok) {
                throw new IllegalStateException("Could not persist Samsung routing baseline");
            }
        }

        @Override
        public void clear() {
            if (!preferences.edit().clear().commit()) {
                throw new IllegalStateException("Could not clear Samsung routing baseline");
            }
        }
    }

    private static final class AndroidGateway implements Gateway {
        private final Object extension;
        private final Method getRoutingStatus;
        private final Method overwriteRoutingTable;
        private final Method forceRoutingTableCommit;

        private AndroidGateway(Object extension, Method getRoutingStatus,
                Method overwriteRoutingTable, Method forceRoutingTableCommit) {
            this.extension = extension;
            this.getRoutingStatus = getRoutingStatus;
            this.overwriteRoutingTable = overwriteRoutingTable;
            this.forceRoutingTableCommit = forceRoutingTableCommit;
        }

        static AndroidGateway resolve(NfcAdapter adapter) {
            if (adapter == null) return null;
            try {
                Method getExt = adapter.getClass().getMethod("getNfcOemExtension");
                Object ext = invoke(adapter, getExt);
                if (ext == null) return null;
                Class<?> extClass = ext.getClass();
                Method getStatus = extClass.getMethod("getRoutingStatus");
                Method overwrite = extClass.getMethod("overwriteRoutingTable",
                        int.class, int.class, int.class, int.class);
                Method commit = extClass.getMethod("forceRoutingTableCommit");
                return new AndroidGateway(ext, getStatus, overwrite, commit);
            } catch (Exception ignored) {
                return null;
            }
        }

        @Override
        public Routes readRoutes() throws Exception {
            Object status = invoke(extension, getRoutingStatus);
            if (status == null) {
                throw new IllegalStateException("getRoutingStatus returned null");
            }
            Class<?> statusClass = status.getClass();
            int def = (Integer) invoke(status, statusClass.getMethod("getDefaultRoute"));
            int iso = (Integer) invoke(status, statusClass.getMethod("getDefaultIsoDepRoute"));
            int off = (Integer) invoke(status, statusClass.getMethod("getDefaultOffHostRoute"));
            return new Routes(def, iso, off);
        }

        @Override
        public void writeRoutes(int protocol, int technology, int emptyAid, int systemCode)
                throws Exception {
            invoke(extension, overwriteRoutingTable, protocol, technology, emptyAid, systemCode);
        }

        @Override
        public int commitRouting() throws Exception {
            Object result = invoke(extension, forceRoutingTableCommit);
            return result instanceof Integer ? (Integer) result : -1;
        }

        @Override
        public boolean writeReportsCommit() {
            try {
                return SamsungHostRouting.writeReportsCommit(
                        Build.VERSION.class.getField("SEM_PLATFORM_INT").getInt(null));
            } catch (ReflectiveOperationException unknown) {
                return false;
            }
        }

        private static Object invoke(Object receiver, Method method, Object... args)
                throws Exception {
            try {
                return method.invoke(receiver, args);
            } catch (InvocationTargetException wrapped) {
                Throwable cause = wrapped.getTargetException();
                if (cause instanceof Exception) throw (Exception) cause;
                if (cause instanceof Error) throw (Error) cause;
                throw wrapped;
            }
        }
    }
}
