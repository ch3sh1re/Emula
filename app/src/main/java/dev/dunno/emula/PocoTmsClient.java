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
    static final class Unavailable extends Exception {
        Unavailable(String reason) { super(reason); }
    }

    private final Object adapter;
    private final Method command;
    private final Method configure;
    private final String model;

    PocoTmsClient(Class<?> api, Object adapter, String model) throws ReflectiveOperationException {
        this.adapter = adapter;
        this.model = model;
        command = api.getMethod("sendNciCommand", byte[].class);
        configure = api.getMethod("setHceTypeAConfig", boolean.class, byte[].class, byte[].class, byte[].class);
    }

    static boolean targetsMalachite(String manufacturer, String device) {
        return "malachite".equalsIgnoreCase(device) && ("xiaomi".equalsIgnoreCase(manufacturer)
                || "poco".equalsIgnoreCase(manufacturer) || "redmi".equalsIgnoreCase(manufacturer));
    }

    static boolean lapis(String manufacturer, String model, String device, String hardware, int sdk) {
        return sdk >= 36 && "Xiaomi".equalsIgnoreCase(manufacturer) && "25080RABDG".equals(model)
                && "lapis".equals(device) && "mt6878".equalsIgnoreCase(hardware);
    }

    static boolean lapis() {
        return lapis(Build.MANUFACTURER, Build.MODEL, Build.DEVICE, Build.HARDWARE, Build.VERSION.SDK_INT);
    }

    static boolean targets() {
        return targetsMalachite(Build.MANUFACTURER, Build.DEVICE) || lapis();
    }

    static PocoTmsClient connect(Context context, Consumer<String> log) throws Exception {
        if (!targets()) {
            throw new Unavailable("This device is outside the TMS trial.");
        }
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            throw new IllegalStateException("Grant Emula permission from your computer:\nadb shell pm grant "
                    + context.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS");
        }
        NfcAdapter nfc = NfcAdapter.getDefaultAdapter(context);
        if (nfc == null || !nfc.isEnabled()) throw new IllegalStateException("Turn on NFC in Settings.");
        Class<?> api;
        try {
            api = Class.forName("com.tms.nfc.TmsNfcAdapter", true, context.getClassLoader());
        } catch (ClassNotFoundException missing) {
            throw new Unavailable("The system TMS library is absent.");
        }
        try {
            Object adapter = call(api.getMethod("getDefaultAdapter", Context.class), null, context);
            if (adapter == null) throw new IllegalStateException("The system TMS adapter is unavailable.");
            String model = (String) call(api.getMethod("getNfcModelName"), adapter);
            if (model == null || model.isEmpty()) throw new IllegalStateException("No live model response from TMS.");
            if (!model.matches("TMS-THN31-[0-9A-Fa-f]{2}")) {
                throw new Unavailable("The NFC service reported a different controller.");
            }
            log.accept("Controller · " + model);
            return new PocoTmsClient(api, adapter, model);
        } catch (UnsupportedOperationException unavailable) {
            if (!nfc.isEnabled()) throw new IllegalStateException("The system NFC service became unavailable.", unavailable);
            throw new Unavailable("The system NFC service did not provide a TMS adapter.");
        } catch (NoSuchMethodException missing) {
            throw new Unavailable("The system TMS library lacks the required NFC-A interface.");
        }
    }

    private static Object call(Method method, Object receiver, Object... arguments) throws Exception {
        try {
            return method.invoke(receiver, arguments);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw new IllegalStateException("TMS service error", error.getCause());
        }
    }

    @Override public String modelName() { return model; }

    @Override public PocoTmsConfig read() throws Exception {
        // Read only the four fields changed by the OEM setter.
        byte[] get = {0x20, 0x03, 0x05, 0x04, 0x30, 0x31, 0x32, 0x33};
        return PocoTmsConfig.readResponse((byte[]) call(command, adapter, get));
    }

    @Override public boolean enable(PocoTmsConfig card) throws Exception {
        return configure(true, PocoTmsConfig.HEX.parseHex(card.uid()));
    }

    @Override public boolean disable() throws Exception {
        return configure(false, new byte[0]);
    }

    private boolean configure(boolean enabled, byte[] uid) throws Exception {
        // The vendor's ATQA argument uses platform then bit-frame, in that order.
        return Boolean.TRUE.equals(call(configure, adapter, enabled, new byte[]{0x00, 0x04},
                new byte[]{0x20}, uid));
    }
}
