package dev.dunno.emula;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

final class WatchNotification {
    private static final String CHANNEL_ID = "emula_active_card";
    private static final int NOTIFICATION_ID = 1001;

    static void showActive(Context context, String cardName) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW
        ));

        Intent openIntent = new Intent(context, WatchActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(context, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        PendingIntent stopPending = WatchStopAlarm.stopIntent(context, PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Action stopAction = new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.deactivate),
                stopPending
        ).build();

        Notification notification = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.watch_splash_icon)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(context.getString(R.string.card_active, cardName))
                .setContentIntent(openPending)
                .addAction(stopAction)
                .setOngoing(true)
                .build();

        manager.notify(NOTIFICATION_ID, notification);
    }

    static void cancel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(NOTIFICATION_ID);
    }
}
