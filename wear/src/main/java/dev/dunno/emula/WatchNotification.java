package dev.dunno.emula;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

final class WatchNotification {
    private static final String CHANNEL_ID = "emula_active_card";
    private static final int NOTIFICATION_ID = 1001;

    private WatchNotification() {}

    // Always read the committed session on WORK. A successful job may only have requested consent.
    static void sync(Context context) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;
            WatchSessionStore store = new WatchSessionStore(context);
            WatchNfcSession.Pending current = store.load();
            if (current == null || !current.active || WatchSessionStore.awaitingStartupRestore(current)
                    || !Build.FINGERPRINT.equals(current.firmware)) {
                manager.cancel(NOTIFICATION_ID);
                return;
            }
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED || !manager.areNotificationsEnabled()) return;
            manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                    context.getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW));

            String name = context.getString(R.string.default_card_name);
            for (SavedCard card : CardStore.getCards(context)) {
                if (card.id.equals(current.cardId)) { name = card.name; break; }
            }
            Intent open = new Intent(context, WatchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openApp = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE);
            boolean failed = WatchNfcRuntime.tilePreferences(context)
                    .getLong("failedStopRevision", -1) == store.revision();
            boolean canStop = !failed && WatchNfcRuntime.canStopInBackground(context, current.path);
            String detail = failed ? context.getString(R.string.open_to_restore)
                    : canStop ? context.getString(R.string.card_active, name)
                    : context.getString(R.string.open_to_stop);
            PendingIntent action = canStop ? WatchStopAlarm.stopIntent(context, store.revision()) : openApp;
            Notification notification = new Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.watch_splash_icon)
                    .setContentTitle(context.getString(R.string.app_name))
                    .setContentText(detail)
                    .setContentIntent(openApp)
                    .addAction(new Notification.Action.Builder(
                            canStop ? android.R.drawable.ic_menu_close_clear_cancel : R.drawable.watch_splash_icon,
                            context.getString(canStop ? R.string.deactivate : R.string.tile_open), action).build())
                    .setOnlyAlertOnce(true)
                    .setLocalOnly(true)
                    .setOngoing(true)
                    .build();
            manager.notify(NOTIFICATION_ID, notification);
        } catch (RuntimeException failure) {
            // Notification settings or a missing channel must never interrupt NFC recovery.
            AppLog.warning("Could not update the watch notification", failure);
        }
    }
}
