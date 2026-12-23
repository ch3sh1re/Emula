package dev.dunno.emula;

import android.app.Activity;
import android.nfc.NfcAdapter;
import android.os.Build;

/**
 * OnePlus Tap to Share V2 can disable listen even after a matching Android OEM readback.
 * The Activity request is temporary. Its void return cannot confirm RF behavior.
 * Owned by the main thread, between serialized hardware operations.
 */
final class OnePlusForegroundListen<T> {
    interface Port<T> {
        void request(T owner);
        void reset(T owner);
    }

    static OnePlusForegroundListen<Activity> forPhone() {
        if (!OnePlusVendorNfcController.reviewedAndroidPhone(
                Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL, Build.DEVICE)) return null;
        return new OnePlusForegroundListen<>(new Port<>() {
            private NfcAdapter adapter(Activity owner) {
                NfcAdapter adapter = NfcAdapter.getDefaultAdapter(owner);
                if (adapter == null) throw new IllegalStateException("NFC unavailable");
                return adapter;
            }

            @Override public void request(Activity owner) {
                adapter(owner).setDiscoveryTechnology(owner,
                        NfcAdapter.FLAG_READER_KEEP, NfcAdapter.FLAG_LISTEN_NFC_PASSIVE_A);
            }

            @Override public void reset(Activity owner) {
                adapter(owner).resetDiscoveryTechnology(owner);
            }
        });
    }

    private final Port<T> port;
    private T owner;
    private OemOperationReport activation;
    private OemOperationReport failed;

    OnePlusForegroundListen(Port<T> port) { this.port = port; }

    void update(NfcUiContext<T> ui, OemOperationReport next) {
        T screen = ui.attached();
        if (next == null || !ui.isResumed()) {
            release();
            return;
        }
        // Opening a dialog should neither reset nor replay the active request.
        if (activation == next && owner == screen) return;
        release();
        if (next == failed || !ui.hasFocus()) return;
        failed = null;
        owner = screen;
        activation = next;
        try {
            port.request(owner);
            next.foregroundListenStatus = "REQUESTED (reader unverified)";
        } catch (RuntimeException | LinkageError error) {
            // The framework can cache the flags on the Activity before throwing.
            failed = next;
            next.foregroundListenStatus = "REQUEST_FAILED " + error.getClass().getSimpleName();
            release();
        }
    }

    void release() {
        if (activation == null) return;
        try {
            port.reset(owner);
            activation.foregroundListenStatus += " / RESET_REQUESTED";
        } catch (RuntimeException | LinkageError error) {
            activation.foregroundListenStatus += " / RESET_FAILED " + error.getClass().getSimpleName();
        } finally {
            activation = null;
            owner = null;
        }
    }
}
