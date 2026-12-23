package dev.dunno.emula;

import android.annotation.SuppressLint;
import android.content.Context;
import android.nfc.NfcAdapter;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Read-only raw NCI checks. They remain available without device-catalog membership. */
@SuppressLint("PrivateApi")
final class LegacyNfcDiagnostics {
    private static final int MESSAGE_TYPE_COMMAND = 1;
    private static final int CORE_GID = 0;
    private static final int CORE_GET_CONFIG_OID = 3;
    private static final int TRANSPORT_OK = 0;
    private static final long RESPONSE_TIMEOUT_MILLIS = 4000;
    private static final long OPTIONAL_RESPONSE_MILLIS = 350;
    private static final long FAILED_RESPONSE_TIMEOUT_MILLIS = 1000;
    private static final int[] PARAMETER_IDS = {
            0x30, 0x31, 0x32, 0x33, 0x58, 0x59, 0x85
    };

    private LegacyNfcDiagnostics() {}

    static boolean isRawNciApiAvailable(Context context) {
        try {
            resolveApi(context);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    enum ProbeMode { DIAGNOSTIC, OPTIONAL, SNAPSHOT }

    static ProbeResult runReadOnlyProbe(Context context) throws Exception {
        return runReadOnlyProbe(context, ProbeMode.DIAGNOSTIC);
    }

    // Retry evidence must come from one response, including the snapshot after OEM Stop.
    static ProbeResult runReadOnlyProbe(Context context, ProbeMode mode) throws Exception {
        RawNciApi api = resolveApi(context);
        if (!api.adapter.isEnabled()) {
            throw new IllegalStateException("NFC is disabled");
        }

        RawOperationReport report = new RawOperationReport(
                RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
        report.stage = "GET_ALL_PARAMETERS";
        Map<Integer, byte[]> values = new LinkedHashMap<>();
        List<Integer> missing = new ArrayList<>();
        for (int id : PARAMETER_IDS) missing.add(id);

        try (DiagnosticSession session = DiagnosticSession.open(api)) {
            if (mode != ProbeMode.DIAGNOSTIC) {
                values.putAll(session.getConfig(buildGetPayload(PARAMETER_IDS), report, report.stage,
                        mode == ProbeMode.OPTIONAL));
                missing.removeAll(values.keySet());
            } else {
                collectConfiguration(session::getConfig, report, values, missing);
            }
        }

        report.stage = "COMPLETE";
        if (values.isEmpty()) {
            report.result = "FAILED";
            report.primaryFailure = "No requested parameters could be validated";
        } else if (missing.isEmpty()) {
            report.result = "OK";
        } else {
            report.result = "PARTIAL_RESULT";
        }

        String userSummary = formatProbe(report, values, missing, false);
        String detailedSummary = formatProbe(report, values, missing, true);
        AppLog.info("Read-only raw NCI probe: result=" + report.result
                + ", parameters=" + values.size());
        return new ProbeResult(userSummary, detailedSummary,
                "result=" + report.result + ", parameters=" + values.size(), values, report);
    }

    interface ConfigurationReader {
        Map<Integer, byte[]> getConfig(byte[] payload, RawOperationReport report,
                String stage) throws Exception;
    }

    /** Separate transport failures from controller rejections before attempting single reads. */
    static void collectConfiguration(ConfigurationReader reader, RawOperationReport report,
            Map<Integer, byte[]> values, List<Integer> missing) throws Exception {
        try {
            Map<Integer, byte[]> combined = reader.getConfig(
                    buildGetPayload(PARAMETER_IDS), report, "GET_ALL_PARAMETERS");
            values.putAll(combined);
            missing.removeAll(combined.keySet());
        } catch (Throwable combinedFailure) {
            if (combinedFailure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw (InterruptedException) combinedFailure;
            }
            report.notes.add("Combined GET_CONFIG failed: " + describeFailure(combinedFailure));
            RawOperationReport.RequestRecord request = report.requests.get(report.requests.size() - 1);
            if (transportUnavailable(request)) {
                report.notes.add("Raw NCI transport did not complete successfully; "
                        + "individual GET_CONFIG requests were skipped.");
                return;
            }
        }

        // A controller-rejected batch may succeed as individual reads. A framework FAILED
        // without RX can itself be the service's 3 s timeout, as on HONOR REA-NX9.
        for (int id : new ArrayList<>(missing)) {
            try {
                Map<Integer, byte[]> single = reader.getConfig(
                        buildGetPayload(new int[] {id}), report,
                        String.format(Locale.US, "GET_0x%02X", id));
                if (single.containsKey(id)) {
                    values.put(id, single.get(id));
                    missing.remove((Integer) id);
                } else {
                    report.notes.add(String.format(Locale.US, "GET_CONFIG omitted 0x%02X", id));
                }
            } catch (Throwable singleFailure) {
                if (singleFailure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    throw (InterruptedException) singleFailure;
                }
                report.notes.add(String.format(Locale.US, "GET 0x%02X failed: %s", id,
                        describeFailure(singleFailure)));
                RawOperationReport.RequestRecord request = report.requests.get(report.requests.size() - 1);
                if (transportUnavailable(request)) {
                    report.notes.add("Raw NCI transport did not complete successfully; "
                            + "remaining GET_CONFIG requests were skipped.");
                    return;
                }
            }
        }
    }

    private static boolean transportUnavailable(RawOperationReport.RequestRecord request) {
        return request.frameworkStatus != null && (request.frameworkStatus == 3
                || (request.frameworkStatus == TRANSPORT_OK && request.rx == null));
    }

    interface ResponseReceiver {
        byte[] await(long timeoutMillis) throws InterruptedException;
    }

    static Map<Integer, byte[]> receiveGetConfig(RawOperationReport report,
            RawOperationReport.RequestRecord request, ResponseReceiver receiver) throws InterruptedException {
        return receiveGetConfig(report, request, receiver, false);
    }

    static Map<Integer, byte[]> receiveGetConfig(RawOperationReport report,
            RawOperationReport.RequestRecord request, ResponseReceiver receiver, boolean optional)
            throws InterruptedException {
        boolean failed = request.frameworkStatus != TRANSPORT_OK;
        if (failed) {
            request.failure = "framework " + RawNciCodec.frameworkStatusName(request.frameworkStatus);
            if (optional || request.frameworkStatus != 3) {
                throw new IllegalStateException(request.failure);
            }
            // Passive observation only: no extra command and no device-specific writer.
            // A late response does not establish the cause or authorize a snapshot.
            report.notes.add("Framework failure observation: waiting up to 1000 ms "
                    + "after framework FAILED for a delayed GET_CONFIG response.");
        }
        long waitMillis = failed ? FAILED_RESPONSE_TIMEOUT_MILLIS : RESPONSE_TIMEOUT_MILLIS;
        if (optional) {
            // The synchronous framework call cannot be cancelled. Never start overlapping NFC work.
            long elapsed = request.frameworkReturnElapsedNanos == null ? 0
                    : TimeUnit.NANOSECONDS.toMillis(request.frameworkReturnElapsedNanos);
            waitMillis = Math.max(0, OPTIONAL_RESPONSE_MILLIS - elapsed);
        }
        byte[] response = receiver.await(waitMillis);
        if (response != null) {
            request.rx = Arrays.copyOf(response, response.length);
            if (request.rx.length > 0) request.controllerStatus = request.rx[0] & 0xFF;
        }
        if (failed) {
            report.notes.add(response == null
                    ? "No GET_CONFIG response arrived during the additional observation window."
                    : "GET_CONFIG response captured despite framework FAILED; evidence only, "
                            + "excluded from the configuration snapshot. No individual GETs follow.");
            throw new IllegalStateException(request.failure);
        }
        if (response == null) {
            request.failure = "timeout waiting for controller response";
            throw new IllegalStateException(request.failure);
        }
        try {
            return RawNciCodec.parseGetConfigResponse(request.rx);
        } catch (IllegalArgumentException malformed) {
            request.failure = malformed.getMessage();
            throw new IllegalStateException(request.failure, malformed);
        }
    }

    static String formatProbe(RawOperationReport report,
            Map<Integer, byte[]> values, List<Integer> missing, boolean detailed) {
        StringBuilder text = new StringBuilder("READ-ONLY PROBE\n\n");
        text.append("Operation: DIAGNOSTIC_GET_CONFIG\n");
        text.append("Result: ").append(report.result).append('\n');
        text.append("Parameters (validated):\n");
        if (values.isEmpty()) {
            text.append("none\n");
        } else {
            for (int id : PARAMETER_IDS) {
                if (!values.containsKey(id)) continue;
                text.append(String.format(Locale.US, "0x%02X %s = %s\n",
                        id, RawNciCodec.parameterName(id),
                        RawNciCodec.hex(values.get(id))));
            }
            for (Map.Entry<Integer, byte[]> entry : values.entrySet()) {
                if (isRequestedParameter(entry.getKey())) continue;
                text.append(String.format(Locale.US, "0x%02X %s = %s\n",
                        entry.getKey(), RawNciCodec.parameterName(entry.getKey()),
                        RawNciCodec.hex(entry.getValue())));
            }
        }
        if (!missing.isEmpty()) {
            text.append("Not validated: ");
            for (int i = 0; i < missing.size(); i++) {
                if (i > 0) text.append(", ");
                text.append(String.format(Locale.US, "0x%02X", missing.get(i)));
            }
            text.append('\n');
        }

        text.append("\nRAW REQUESTS\n");
        for (RawOperationReport.RequestRecord request : report.requests) {
            appendRequest(text, request, detailed);
        }
        if (detailed) {
            for (String note : report.notes) text.append("Note: ").append(note).append('\n');
        }
        return text.toString().trim();
    }

    private static void appendRequest(StringBuilder text,
            RawOperationReport.RequestRecord request, boolean detailed) {
        text.append('\n').append(request.stage).append('\n');
        text.append("TX: ").append(RawNciCodec.hex(request.tx)).append('\n');
        text.append("Framework: ");
        if (request.frameworkStatus == null) {
            text.append("not sent\n");
        } else {
            text.append(RawNciCodec.frameworkStatusName(request.frameworkStatus))
                    .append(" (").append(request.frameworkStatus).append(")\n");
        }
        text.append("RX: ").append(RawNciCodec.hex(request.rx)).append('\n');
        text.append("Controller: ");
        if (request.controllerStatus == null) {
            text.append("no response\n");
        } else {
            text.append(RawNciCodec.nciStatusName(request.controllerStatus))
                    .append(String.format(Locale.US, " (0x%02X)\n",
                            request.controllerStatus));
        }
        if (detailed && request.durationMillis != null) {
            text.append("Duration: ").append(request.durationMillis).append(" ms\n");
        }
        if (detailed) {
            appendTiming(text, "Framework return after", request.frameworkReturnElapsedNanos);
            appendTiming(text, "Response callback after", request.callbackElapsedNanos);
            if (request.frameworkReturnElapsedNanos != null && request.callbackElapsedNanos != null) {
                appendTiming(text, "Callback minus framework return",
                        request.callbackElapsedNanos - request.frameworkReturnElapsedNanos);
            }
        }
        if (Integer.valueOf(3).equals(request.frameworkStatus) && request.rx != null) {
            // Decode for display only. Failed transport must never populate ProbeResult.configuration.
            try {
                Map<Integer, byte[]> observed = RawNciCodec.parseGetConfigResponse(request.rx);
                text.append("Observed parameters (framework FAILED; evidence only):\n");
                for (Map.Entry<Integer, byte[]> entry : observed.entrySet()) {
                    text.append(String.format(Locale.US, "0x%02X %s = %s\n",
                            entry.getKey(), RawNciCodec.parameterName(entry.getKey()),
                            RawNciCodec.hex(entry.getValue())));
                }
            } catch (IllegalArgumentException invalid) {
                text.append("Observed response not decoded: ").append(invalid.getMessage()).append('\n');
            }
        }
        if (request.failure != null) text.append("Failure: ").append(request.failure).append('\n');
    }

    private static void appendTiming(StringBuilder text, String label, Long nanos) {
        if (nanos != null) {
            text.append(String.format(Locale.US, "%s: %.3f ms\n", label, nanos / 1_000_000.0));
        }
    }

    /** A callback belongs to the active observation only; retain its first matching response. */
    static final class PendingResponse {
        private final long startNanos;
        private final CountDownLatch ready = new CountDownLatch(1);
        private byte[] payload;
        private Long elapsedNanos;
        private boolean closed;

        PendingResponse(long startNanos) { this.startNanos = startNanos; }

        synchronized void record(int gid, int oid, byte[] response, long nowNanos) {
            if (closed || elapsedNanos != null || gid != CORE_GID || oid != CORE_GET_CONFIG_OID) return;
            payload = response == null ? new byte[0] : Arrays.copyOf(response, response.length);
            elapsedNanos = nowNanos - startNanos;
            ready.countDown();
        }

        byte[] await(long timeoutMillis) throws InterruptedException {
            if (!ready.await(timeoutMillis, TimeUnit.MILLISECONDS)) return null;
            synchronized (this) {
                return Arrays.copyOf(payload, payload.length);
            }
        }

        synchronized void finish(RawOperationReport.RequestRecord request) {
            closed = true;
            request.callbackElapsedNanos = elapsedNanos;
        }
    }

    private static byte[] buildGetPayload(int[] ids) {
        byte[] payload = new byte[ids.length + 1];
        payload[0] = (byte) ids.length;
        for (int i = 0; i < ids.length; i++) payload[i + 1] = (byte) ids[i];
        return payload;
    }

    private static boolean isRequestedParameter(int candidate) {
        for (int id : PARAMETER_IDS) {
            if (id == candidate) return true;
        }
        return false;
    }

    private static RawNciApi resolveApi(Context context) throws Exception {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
        if (adapter == null) throw new IllegalStateException("NFC is unavailable");

        Class<?> callbackClass = Class.forName(
                "android.nfc.NfcAdapter$NfcVendorNciCallback");
        Method sendMethod = findMethod(adapter.getClass(), "sendVendorNciMessage",
                int.class, int.class, int.class, byte[].class);
        Method registerCallbackMethod = findMethod(adapter.getClass(),
                "registerNfcVendorNciCallback", Executor.class, callbackClass);
        Method unregisterCallbackMethod = findMethod(adapter.getClass(),
                "unregisterNfcVendorNciCallback", callbackClass);
        return new RawNciApi(adapter, callbackClass, sendMethod,
                registerCallbackMethod, unregisterCallbackMethod);
    }

    private static final class DiagnosticSession implements AutoCloseable {
        final RawNciApi api;
        final Object callback;
        volatile PendingResponse pendingResponse;

        private DiagnosticSession(RawNciApi api, Object callback) {
            this.api = api;
            this.callback = callback;
        }

        static DiagnosticSession open(RawNciApi api) throws Exception {
            DiagnosticSession[] holder = new DiagnosticSession[1];
            InvocationHandler callbackHandler = (proxy, method, arguments) -> {
                if (method.getDeclaringClass() == Object.class) {
                    if ("toString".equals(method.getName())) return "RawNciDiagnosticCallback";
                    if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                    if ("equals".equals(method.getName())) {
                        return arguments != null && arguments.length == 1
                                && proxy == arguments[0];
                    }
                }
                DiagnosticSession session = holder[0];
                if (session != null && "onVendorNciResponse".equals(method.getName())
                        && arguments != null && arguments.length == 3) {
                    PendingResponse pending = session.pendingResponse;
                    if (pending != null) pending.record((Integer) arguments[0],
                            (Integer) arguments[1], (byte[]) arguments[2], System.nanoTime());
                }
                return null;
            };
            Object callback = Proxy.newProxyInstance(
                    api.callbackClass.getClassLoader(),
                    new Class<?>[] {api.callbackClass}, callbackHandler);
            DiagnosticSession session = new DiagnosticSession(api, callback);
            holder[0] = session;
            invoke(api.adapter, api.registerCallbackMethod, (Executor) Runnable::run, callback);
            return session;
        }

        Map<Integer, byte[]> getConfig(byte[] payload, RawOperationReport report,
                String stage) throws Exception {
            return getConfig(payload, report, stage, false);
        }

        Map<Integer, byte[]> getConfig(byte[] payload, RawOperationReport report,
                String stage, boolean optional) throws Exception {
            RawOperationReport.RequestRecord request = report.addRequest(
                    RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG,
                    null, stage, "GET_CONFIG", payload);
            long startNanos = System.nanoTime();
            PendingResponse pending = new PendingResponse(startNanos);
            pendingResponse = pending;
            try {
                Object result = invoke(api.adapter, api.sendMethod,
                        MESSAGE_TYPE_COMMAND, CORE_GID, CORE_GET_CONFIG_OID,
                        Arrays.copyOf(payload, payload.length));
                request.frameworkReturnElapsedNanos = System.nanoTime() - startNanos;
                if (!(result instanceof Integer)) {
                    request.failure = "unexpected framework return: " + result;
                    throw new IllegalStateException(request.failure);
                }
                request.frameworkStatus = (Integer) result;
                return receiveGetConfig(report, request, pending::await, optional);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                if (request.failure == null) request.failure = "interrupted";
                throw interrupted;
            } finally {
                pending.finish(request);
                pendingResponse = null;
                request.durationMillis = TimeUnit.NANOSECONDS.toMillis(
                        System.nanoTime() - startNanos);
            }
        }

        @Override
        public void close() {
            try {
                invoke(api.adapter, api.unregisterCallbackMethod, callback);
            } catch (Throwable failure) {
                AppLog.warning("Unable to unregister raw NCI diagnostic callback", failure);
            }
        }
    }

    static final class ProbeResult {
        final String userSummary;
        final String detailedSummary;
        final String logSummary;
        final Map<Integer, byte[]> configuration;
        final RawOperationReport report;

        ProbeResult(String userSummary, String detailedSummary, String logSummary,
                Map<Integer, byte[]> configuration) {
            this(userSummary, detailedSummary, logSummary, configuration, null);
        }

        ProbeResult(String userSummary, String detailedSummary, String logSummary,
                Map<Integer, byte[]> configuration, RawOperationReport report) {
            this.userSummary = userSummary;
            this.detailedSummary = detailedSummary;
            this.logSummary = logSummary;
            this.report = report;
            Map<Integer, byte[]> snapshot = new LinkedHashMap<>();
            for (Map.Entry<Integer, byte[]> entry : configuration.entrySet()) {
                snapshot.put(entry.getKey(), Arrays.copyOf(
                        entry.getValue(), entry.getValue().length));
            }
            this.configuration = Collections.unmodifiableMap(snapshot);
        }
    }

    private static final class RawNciApi {
        final NfcAdapter adapter;
        final Class<?> callbackClass;
        final Method sendMethod;
        final Method registerCallbackMethod;
        final Method unregisterCallbackMethod;

        RawNciApi(NfcAdapter adapter, Class<?> callbackClass, Method sendMethod,
                Method registerCallbackMethod, Method unregisterCallbackMethod) {
            this.adapter = adapter;
            this.callbackClass = callbackClass;
            this.sendMethod = sendMethod;
            this.registerCallbackMethod = registerCallbackMethod;
            this.unregisterCallbackMethod = unregisterCallbackMethod;
        }
    }

    private static String describeFailure(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.trim().isEmpty()
                ? failure.getClass().getSimpleName() : message;
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        try {
            return owner.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException publicLookupFailed) {
            return owner.getDeclaredMethod(name, parameterTypes);
        }
    }

    private static Object invoke(Object receiver, Method method, Object... arguments)
            throws Exception {
        try {
            method.setAccessible(true);
        } catch (Throwable ignored) {
            // The methods are public System APIs when their feature flag is enabled.
        }
        return method.invoke(receiver, arguments);
    }
}
