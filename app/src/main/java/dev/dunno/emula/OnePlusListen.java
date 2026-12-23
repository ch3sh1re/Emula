package dev.dunno.emula;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.os.Build;

/** One temporary discovery request on the main thread, between serialized NFC operations. */
final class OnePlusListen<T> {
    interface Port<T> {
        // A null owner requests the temporary, process-scoped Android 17 mode.
        void request(T owner);
        void reset(T owner);
    }

    static OnePlusListen<Activity> forPhone(Context application) {
        if (!OnePlusVendorNfcController.reviewedAndroidPhone(
                Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL, Build.DEVICE)) return null;
        return new OnePlusListen<>(new Port<>() {
            private NfcAdapter adapter() {
                NfcAdapter adapter = NfcAdapter.getDefaultAdapter(application);
                if (adapter == null || !adapter.isEnabled()) throw new IllegalStateException("NFC unavailable");
                return adapter;
            }

            @Override public void request(Activity owner) {
                if (owner == null && application.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                        != PackageManager.PERMISSION_GRANTED) throw new SecurityException("NFC permission missing");
                adapter().setDiscoveryTechnology(owner,
                        NfcAdapter.FLAG_READER_KEEP, NfcAdapter.FLAG_LISTEN_NFC_PASSIVE_A);
            }

            @Override public void reset(Activity owner) {
                adapter().resetDiscoveryTechnology(owner);
            }
        });
    }

    private final Port<T> port;
    private T owner;
    private PhoneActivationEvidence activation;
    private PhoneActivationEvidence failedForeground;
    private PhoneActivationEvidence failedBackground;
    private String status;

    OnePlusListen(Port<T> port) { this.port = port; }

    void update(NfcUiContext<T> ui, PhoneActivationEvidence next) {
        if (next == null) {
            release();
            return;
        }
        // Keep the existing request across dialogs and until the new screen gains focus.
        if (activation != next) release();
        if (ui.isResumed() && !ui.hasFocus()) return;
        T screen = ui.isResumed() ? ui.attached() : null;
        if (activation == next && owner == screen) return;
        if (next == (screen == null ? failedBackground : failedForeground)) return;
        release();
        try {
            port.request(screen);
            owner = screen;
            activation = next;
            status = "REQUESTED (reader unverified)";
            next.listenStatus(screen == null, status);
        } catch (RuntimeException | LinkageError error) {
            status = "REQUEST_FAILED " + error.getClass().getSimpleName();
            if (screen == null) {
                // A global reset could clear another app's request. Never reset a denied request.
                failedBackground = next;
                next.listenStatus(true, status);
            } else {
                // The framework can cache flags on the Activity before throwing.
                failedForeground = next;
                owner = screen;
                activation = next;
                release();
            }
        }
    }

    void releaseActivity() {
        if (owner != null) release();
    }

    void adapterOff() {
        // Android already dropped any process request when NFC turned off.
        if (owner != null) release();
        else if (activation != null) {
            activation.listenStatus(true, status + " / NFC_OFF");
            activation = null;
        }
    }

    void release() {
        if (activation == null) return;
        try {
            port.reset(owner);
            status += " / RESET_REQUESTED";
        } catch (RuntimeException | LinkageError error) {
            status += " / RESET_FAILED " + error.getClass().getSimpleName();
        } finally {
            activation.listenStatus(owner == null, status);
            activation = null;
            owner = null;
        }
    }
}
