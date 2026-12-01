package dev.dunno.emula;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.os.Build;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/** Uses the OEM's optional shared library and its service-side permission checks. */
final class PocoTmsClient implements PocoTmsSession.Controller {
    private final Object adapter;
    private final Method command;
    private final Method configure;

    PocoTmsClient(Class<?> api, Object adapter) throws ReflectiveOperationException {
        this.adapter = adapter;
        command = api.getMethod("sendNciCommand", byte[].class);
        configure = api.getMethod("setHceTypeAConfig", boolean.class, byte[].class, byte[].class, byte[].class);
    }

    static boolean targets(String manufacturer, String device) {
        return "malachite".equalsIgnoreCase(device) && ("xiaomi".equalsIgnoreCase(manufacturer)
                || "poco".equalsIgnoreCase(manufacturer) || "redmi".equalsIgnoreCase(manufacturer));
    }

    static PocoTmsClient connect(Context context, Consumer<String> log) throws Exception {
        if (!targets(Build.MANUFACTURER, Build.DEVICE)) {
            throw new IllegalStateException("This trial is for Xiaomi/POCO malachite.");
        }
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            throw new IllegalStateException("Grant Emula permission from your computer:\nadb shell pm grant "
                    + context.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS");
        }
        NfcAdapter nfc = NfcAdapter.getDefaultAdapter(context);
        if (nfc == null || !nfc.isEnabled()) throw new IllegalStateException("Turn NFC on in Settings, then check again.");
        Class<?> api;
        try {
            api = Class.forName("com.tms.nfc.TmsNfcAdapter", true, context.getClassLoader());
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("The system TMS client library is unavailable.", missing);
        }
        Object adapter;
        try {
            adapter = call(api.getMethod("getDefaultAdapter", Context.class), null, context);
        } catch (UnsupportedOperationException unavailable) {
            throw new IllegalStateException("The system NFC service did not provide the TMS adapter.", unavailable);
        }
        if (adapter == null) throw new IllegalStateException("The system TMS adapter is unavailable.");
        String model = (String) call(api.getMethod("getNfcModelName"), adapter);
        if (model == null || !model.matches("TMS-THN31-[0-9A-Fa-f]{2}")) {
            throw new IllegalStateException("The TMS service did not identify a live THN31 controller.");
        }
        log.accept("Controller · " + model);
        return new PocoTmsClient(api, adapter);
    }

    private static Object call(Method method, Object receiver, Object... arguments) throws Exception {
        try {
            return method.invoke(receiver, arguments);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw new IllegalStateException("TMS service error", error.getCause());
        }
    }

    @Override public PocoTmsConfig read() throws Exception {
        // The only raw request in this test is a read of the four fields changed by the OEM setter.
        byte[] get = {0x20, 0x03, 0x05, 0x04, 0x30, 0x31, 0x32, 0x33};
        return PocoTmsConfig.readResponse((byte[]) call(command, adapter, get));
    }

    @Override public boolean enableTest() throws Exception {
        return configure(true, PocoTmsConfig.HEX.parseHex(PocoTmsConfig.TEST.uid()));
    }

    @Override public boolean disableTest() throws Exception {
        return configure(false, new byte[0]);
    }

    private boolean configure(boolean enabled, byte[] uid) throws Exception {
        // The vendor's ATQA argument uses platform then bit-frame, in that order.
        return Boolean.TRUE.equals(call(configure, adapter, enabled, new byte[]{0x00, 0x04},
                new byte[]{0x20}, uid));
    }
}
