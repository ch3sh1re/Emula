package dev.dunno.emula;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/** Process-independent backup. Never starts an Activity or activates a saved card. */
public final class PhoneStopAlarm extends BroadcastReceiver {
    static final String SECONDS = "auto_stop_seconds";

    static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("app_settings", Context.MODE_PRIVATE);
    }

    static int configuredSeconds(Context context) {
        // Earlier versions stored up to an hour. Keep the timer enabled without changing a live deadline.
        int saved = settings(context).getInt(SECONDS, 0);
        return Math.max(0, Math.min(saved, PhoneAutoStop.MAX_SECONDS));
    }

    @Override public void onReceive(Context context, Intent intent) {
        String token = intent.getIdentifier();
        if (token == null) return;
        PendingResult result = goAsync();
        PhoneNfcRuntime.get(context).autoStop(token, result::finish);
    }

    static final class Scheduler implements PhoneAutoStop.Scheduler {
        private final Context context;
        private final AlarmManager alarms;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final SharedPreferences journal;
        private Runnable awake;
        private AlarmManager.OnAlarmListener wake;

        Scheduler(Context context) {
            this.context = context;
            alarms = context.getSystemService(AlarmManager.class);
            journal = context.getSharedPreferences("phone_auto_stop", Context.MODE_PRIVATE);
        }

        @Override public int seconds() { return configuredSeconds(context); }
        @Override public long elapsed() { return SystemClock.elapsedRealtime(); }

        @Override public PhoneAutoStop.Alarm saved() {
            String id = journal.getString("token", null);
            long at = journal.getLong("at", 0);
            if (id == null || at <= 0 || !Build.FINGERPRINT.equals(journal.getString("firmware", null))) {
                return null;
            }
            return new PhoneAutoStop.Alarm(id, at);
        }

        private PendingIntent intent(PhoneAutoStop.Alarm alarm, int flags) {
            Intent stop = new Intent(context, PhoneStopAlarm.class).setIdentifier(alarm.id());
            return PendingIntent.getBroadcast(context, 0, stop, flags | PendingIntent.FLAG_IMMUTABLE);
        }

        @Override public void replace(PhoneAutoStop.Alarm previous, PhoneAutoStop.Alarm next) {
            if (awake != null) main.removeCallbacks(awake);
            if (previous != null) {
                try {
                    if (wake != null) alarms.cancel(wake);
                    PendingIntent backup = intent(previous, PendingIntent.FLAG_NO_CREATE);
                    if (backup != null) {
                        alarms.cancel(backup);
                        backup.cancel();
                    }
                } catch (RuntimeException error) {
                    // A late alarm still has to match the worker-owned token.
                    AppLog.warning("Could not cancel NFC timer", error);
                }
            }
            awake = null;
            wake = null;
            SharedPreferences.Editor record = journal.edit().clear();
            if (next != null) {
                record.putString("token", next.id()).putLong("at", next.atElapsed())
                        .putString("firmware", Build.FINGERPRINT);
                // Android can round very short alarms up. Keep an awake callback as well.
                awake = () -> PhoneNfcRuntime.get(context).autoStop(next.id(), null);
                main.postDelayed(awake, Math.max(0, next.atElapsed() - elapsed()));
            }
            if (!record.commit()) AppLog.warning("Could not persist NFC timer");
            if (next == null) return;
            try {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        next.atElapsed(), intent(next, 0));
            } catch (RuntimeException error) {
                AppLog.warning("NFC timer backup unavailable", error);
            }
            try {
                wake = awake::run;
                alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        next.atElapsed(), "Emula auto-stop", wake, main);
            } catch (RuntimeException error) {
                AppLog.warning("NFC timer wakeup unavailable", error);
            }
        }
    }
}
