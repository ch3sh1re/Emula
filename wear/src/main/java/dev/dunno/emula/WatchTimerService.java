package dev.dunno.emula;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

public final class WatchTimerService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable stopRunnable;

    static void start(Context context, String timerId, long stopAtElapsed) {
        if (timerId == null || timerId.isEmpty() || stopAtElapsed <= 0) {
            stop(context);
            return;
        }
        Intent intent = new Intent(context, WatchTimerService.class)
                .putExtra("timerId", timerId)
                .putExtra("stopAtElapsed", stopAtElapsed);
        context.startForegroundService(intent);
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, WatchTimerService.class));
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String timerId = intent.getStringExtra("timerId");
        long stopAtElapsed = intent.getLongExtra("stopAtElapsed", 0);
        if (timerId == null || timerId.isEmpty() || stopAtElapsed <= 0) {
            stopSelf();
            return START_NOT_STICKY;
        }

        startForegroundNotification();

        if (stopRunnable != null) handler.removeCallbacks(stopRunnable);
        long delay = Math.max(0, stopAtElapsed - SystemClock.elapsedRealtime());
        stopRunnable = () -> WatchNfcRuntime.WORK.execute(() -> {
            try {
                Context context = getApplicationContext();
                WatchStopAlarm.stopIfDue(context, timerId);
            } finally {
                handler.post(this::stopSelf);
            }
        });
        handler.postDelayed(stopRunnable, delay);

        return START_NOT_STICKY;
    }

    private void startForegroundNotification() {
        Notification notification = WatchNotification.buildNotification(this);
        startForeground(WatchNotification.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
    }

    @Override
    public void onDestroy() {
        if (stopRunnable != null) {
            handler.removeCallbacks(stopRunnable);
            stopRunnable = null;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
