package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;
import android.os.Build;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Samsung One UI 8.0 configures default NFC-A / ISO-DEP listen routes to eSE in vendor config.
 * On the raw NCI path, route listen traffic to Device Host (DH) during an active card session
 * and restore the saved routing baseline on stop, rollback, or startup recovery.
 */
final class SamsungHostRouting {
    static final String PREFS = "samsung_host_routing";
    static final int ROUTE_UNCHANGED = -1;
    static final int ROUTE_DH = 0;

    private SamsungHostRouting() {}

    static boolean targets(String manufacturer) {
        return "samsung".equalsIgnoreCase(manufacturer);
    }

    static boolean targets(Context context) {
        return targets(Build.MANUFACTURER)
                && !context.getPackageManager().hasSystemFeature("android.hardware.type.watch");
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

    interface Gateway {
        Routes readRoutes() throws Exception;
        void writeRoutes(int protocol, int technology, int emptyAid, int systemCode) throws Exception;
        int commitRouting() throws Exception;
    }

    interface Store {
        Routes loadBaseline();
        void saveBaseline(Routes routes);
        void clear();
    }

    static void activate(Context context, NfcAdapter adapter, RawOperationReport report) {
        if (!targets(context)) return;
        try {
            Gateway gateway = AndroidGateway.resolve(adapter);
            if (gateway == null) {
                if (report != null) {
                    report.notes.add("Samsung host routing: NfcOemExtension routing API unavailable");
                }
                return;
            }
            activate(gateway, new PrefsStore(prefs(context)), report);
        } catch (Exception failure) {
            if (report != null) {
                report.notes.add("Samsung host routing failed: " + describe(failure));
            }
            AppLog.warning("Samsung host routing activation failed", failure);
        }
    }

    static void activate(Gateway gateway, Store store, RawOperationReport report) throws Exception {
        Routes current = gateway.readRoutes();
        Routes saved = store.loadBaseline();
        if (saved == null) {
            if (current.isAllDh()) {
                if (report != null) {
                    report.notes.add("Samsung host routing already on DH (" + current + ")");
                }
                return;
            }
            store.saveBaseline(current);
        }
        if (!current.isAllDh()) {
            gateway.writeRoutes(ROUTE_DH, ROUTE_DH, ROUTE_DH, ROUTE_UNCHANGED);
            int status = gateway.commitRouting();
            Routes after = gateway.readRoutes();
            if (report != null) {
                report.notes.add("Samsung host routing switched " + current + " -> " + after
                        + " (commit=" + status + ")");
            }
        } else if (report != null) {
            report.notes.add("Samsung host routing retained on DH (" + current + ")");
        }
    }

    static void verifyAfterResume(Context context, NfcAdapter adapter, RawOperationReport report) {
        if (!targets(context) || !hasPendingRestore(context)) return;
        try {
            Gateway gateway = AndroidGateway.resolve(adapter);
            if (gateway == null) return;
            Routes current = gateway.readRoutes();
            if (!current.isAllDh()) {
                gateway.writeRoutes(ROUTE_DH, ROUTE_DH, ROUTE_DH, ROUTE_UNCHANGED);
                int status = gateway.commitRouting();
                Routes reapplied = gateway.readRoutes();
                if (report != null) {
                    report.notes.add("Samsung host routing reapplied after resume -> "
                            + reapplied + " (commit=" + status + ")");
                }
            } else if (report != null) {
                report.notes.add("Samsung host routing verified after resume (" + current + ")");
            }
        } catch (Exception failure) {
            if (report != null) {
                report.notes.add("Samsung host routing post-resume check failed: " + describe(failure));
            }
        }
    }

    static void restore(Context context, NfcAdapter adapter, RawOperationReport report)
            throws Exception {
        if (!hasPendingRestore(context)) return;
        Gateway gateway = AndroidGateway.resolve(adapter);
        if (gateway == null) {
            throw new IllegalStateException("Samsung NfcOemExtension routing API unavailable for restore");
        }
        restore(gateway, new PrefsStore(prefs(context)), report);
    }

    static void restore(Gateway gateway, Store store, RawOperationReport report) throws Exception {
        Routes baseline = store.loadBaseline();
        if (baseline == null) {
            store.clear();
            return;
        }
        Routes current = gateway.readRoutes();
        if (!baseline.equals(current)) {
            gateway.writeRoutes(baseline.isoDepRoute, baseline.offHostRoute,
                    baseline.defaultRoute, ROUTE_UNCHANGED);
            int status = gateway.commitRouting();
            Routes restored = gateway.readRoutes();
            if (report != null) {
                report.notes.add("Samsung host routing restored " + current + " -> " + restored
                        + " (commit=" + status + ")");
            }
            if (!baseline.equals(restored)) {
                throw new IllegalStateException("Samsung host routing did not restore to " + baseline
                        + " (actual " + restored + ")");
            }
        } else if (report != null) {
            report.notes.add("Samsung host routing already matches baseline (" + baseline + ")");
        }
        store.clear();
    }

    private static String describe(Throwable error) {
        String msg = error.getMessage();
        return msg == null || msg.isEmpty()
                ? error.getClass().getSimpleName()
                : error.getClass().getSimpleName() + ": " + msg;
    }

    private static final class PrefsStore implements Store {
        private final SharedPreferences preferences;

        PrefsStore(SharedPreferences preferences) {
            this.preferences = preferences;
        }

        @Override
        public Routes loadBaseline() {
            if (!preferences.getBoolean("pending", false)) return null;
            return new Routes(
                    preferences.getInt("default_route", 1),
                    preferences.getInt("isodep_route", 1),
                    preferences.getInt("offhost_route", 1));
        }

        @Override
        public void saveBaseline(Routes routes) {
            boolean ok = preferences.edit()
                    .putBoolean("pending", true)
                    .putString("fingerprint", Build.FINGERPRINT)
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
            return result instanceof Integer ? (Integer) result : 0;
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
