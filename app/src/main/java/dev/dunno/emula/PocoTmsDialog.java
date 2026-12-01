package dev.dunno.emula;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

final class PocoTmsDialog {
    private final Activity host;
    private final Dialog dialog;
    private final PhoneNfcRuntime runtime;
    private final PocoTmsTrial trial;
    private final Button check, start, stop;
    private final CheckBox consent;
    private final TextView status, report;
    private boolean starting;
    private String errorMessage;

    static Dialog show(Activity host, PhoneNfcRuntime runtime, Consumer<String> copy, Runnable onClose) {
        return new PocoTmsDialog(host, runtime, copy, onClose).dialog;
    }

    private PocoTmsDialog(Activity host, PhoneNfcRuntime runtime, Consumer<String> copy, Runnable onClose) {
        this.host = host;
        this.runtime = runtime;
        trial = runtime.tmsTrial;
        dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = AppDialogs.panel(host, R.string.poco_tms_app_name);
        View body = host.getLayoutInflater().inflate(R.layout.poco_tms_test, panel, false);
        panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        Button close = AppDialogs.action(host, R.string.action_close);
        close.setOnClickListener(v -> dialog.dismiss());
        panel.addView(close);
        TextView uid = body.findViewById(R.id.poco_tms_uid);
        uid.setText(host.getString(R.string.poco_tms_uid_label, PocoTmsConfig.TEST.displayUid()));
        check = body.findViewById(R.id.poco_tms_check);
        start = body.findViewById(R.id.poco_tms_start);
        stop = body.findViewById(R.id.poco_tms_stop);
        status = body.findViewById(R.id.poco_tms_status);
        report = body.findViewById(R.id.poco_tms_report);
        consent = body.findViewById(R.id.poco_tms_confirm);
        check.setOnClickListener(v -> submit(PocoTmsTrial.Action.CHECK));
        start.setOnClickListener(v -> submit(PocoTmsTrial.Action.START));
        stop.setOnClickListener(v -> submit(PocoTmsTrial.Action.STOP));
        consent.setOnCheckedChangeListener((button, checked) -> render());
        body.findViewById(R.id.poco_tms_copy).setOnClickListener(v -> copy.accept(trial.report()));
        Runnable refresh = this::render;
        runtime.addListener(refresh);
        dialog.setOnDismissListener(ignored -> {
            runtime.removeListener(refresh);
            if (starting || trial.hasOriginal()) runtime.runTmsTest(PocoTmsTrial.Action.STOP, false, null);
            onClose.run();
        });
        AppDialogs.show(host, dialog, panel);
        render();
    }

    private void submit(PocoTmsTrial.Action action) {
        starting = action == PocoTmsTrial.Action.START;
        errorMessage = null;
        runtime.runTmsTest(action, consent.isChecked(), (ignored, failure) -> {
            starting = false;
            if (!dialog.isShowing()) return;
            if (failure != null) errorMessage = PhoneNfcRuntime.message(host, failure);
            render();
        });
    }

    private void render() {
        boolean busy = runtime.isBusy();
        boolean idle = !busy && !runtime.activeOrRecovery();
        check.setEnabled(idle);
        consent.setEnabled(idle);
        start.setEnabled(idle && consent.isChecked());
        stop.setEnabled(!busy && trial.hasOriginal());
        String message = trial.status();
        if (busy) message = host.getString(R.string.poco_tms_busy);
        else if (errorMessage != null) message = errorMessage;
        else if (!trial.hasOriginal() && !idle) message = host.getString(R.string.background_busy);
        status.setText(message);
        report.setText(trial.hasReport() ? trial.report() : "");
        if (trial.active()) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
