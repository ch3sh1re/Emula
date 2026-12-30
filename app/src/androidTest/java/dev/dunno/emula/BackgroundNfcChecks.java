package dev.dunno.emula;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.service.quicksettings.TileService;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Real Android service/router/notification lifecycle, with a fake controller that never touches NFC. */
final class BackgroundNfcChecks {
    private static final class Backend implements PhoneNfcSession.Backend {
        final List<SavedCard> cards;
        volatile String active, last, retryId;
        public String pendingUidRetryId() { return retryId; }
        volatile boolean pending, fail, flagOnly;
        volatile int bootChecks;
        volatile int restores, writes;
        volatile CountDownLatch changeEntered, allowChange;
        Backend(List<SavedCard> cards) { this.cards = cards; }
        public List<SavedCard> cards() { return cards; }
        public String activeId() { return active; }
        public String lastCardId() { return last; }
        public boolean recoveryPending() { return pending; }
        public boolean flagOnlyBootCheckPending() { return flagOnly; }
        public void checkFlagOnlyBootRecord() { bootChecks++; flagOnly = false; }
        volatile NfcUiContext<Activity> requiredWindow;
        public boolean stopNeedsScreen() { return requiredWindow != null; }
        public PhoneNfcSession.Reason preflight(SavedCard card) {
            return requiredWindow != null && !requiredWindow.hasFocus()
                    ? PhoneNfcSession.Reason.FOREGROUND_REQUIRED : null;
        }
        public void remember(SavedCard card) { last = card.id; }
        public void forgetActive() { active = null; CardSession.clearActiveCard(); }
        public void checkLockCard(SavedCard card) {}
        public void activateLockCard(SavedCard card) throws Exception { change(card, false); }
        public boolean initialize() {
            check(!pending || requiredWindow == null || requiredWindow.hasFocus(),
                    "Foreground recovery needs a focused Activity");
            restores++;
            pending = false;
            forgetActive();
            return true;
        }
        public void change(SavedCard card, boolean confirmed) throws Exception {
            if (changeEntered != null) {
                changeEntered.countDown();
                if (!allowChange.await(10, TimeUnit.SECONDS)) throw new AssertionError("Change gate timed out");
            }
            check(requiredWindow == null || requiredWindow.hasFocus(), "This path needs a focused Activity");
            writes++;
            if (fail) { pending = true; throw new IllegalStateException("Simulated restoration failure"); }
            active = card == null ? null : card.id;
            if (card == null) retryId = null;
            pending = false;
            CardSession.setActiveCardId(active);
        }
    }

    static void lifecycle(Instrumentation test) throws Exception {
        Context context = test.getTargetContext();
        Application app = (Application) context.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences("office_cards", Context.MODE_PRIVATE);
        String originalCards = prefs.getString("cards", null);
        SharedPreferences settings = PhoneStopAlarm.settings(context);
        boolean saved = settings.contains(PhoneStopAlarm.SECONDS);
        boolean noticeSeen = settings.getBoolean(AutoStopDialog.NOTICE_SEEN, false);
        int originalSeconds = settings.getInt(PhoneStopAlarm.SECONDS, 0);
        SavedCard first = new SavedCard("background-test-a", "Background A", new byte[] {1, 2, 3, 4});
        SavedCard second = new SavedCard("background-test-b", "Background B", new byte[] {4, 3, 2, 1});
        Backend backend = new Backend(List.of(first, second));
        AtomicReference<PhoneNfcRuntime> previous = new AtomicReference<>();
        AtomicReference<PhoneNfcRuntime> installed = new AtomicReference<>();
        AtomicInteger mainOpened = new AtomicInteger(), routerOpened = new AtomicInteger();
        Application.ActivityLifecycleCallbacks callbacks = new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity activity, Bundle state) {
                if (activity instanceof MainActivity) mainOpened.incrementAndGet();
                if (activity instanceof CardActionActivity) routerOpened.incrementAndGet();
            }
            public void onActivityStarted(Activity a) { }
            public void onActivityResumed(Activity a) { }
            public void onActivityPaused(Activity a) { }
            public void onActivityStopped(Activity a) { }
            public void onActivitySaveInstanceState(Activity a, Bundle state) { }
            public void onActivityDestroyed(Activity a) { }
        };
        test.getUiAutomation().adoptShellPermissionIdentity();
        try {
            test.runOnMainSync(() -> {
                previous.set(PhoneNfcRuntime.installForTest(context, backend));
                installed.set(PhoneNfcRuntime.get(context));
                settings.edit().remove(PhoneStopAlarm.SECONDS).remove(AutoStopDialog.NOTICE_SEEN).apply();
                CardStore.replaceAll(context, backend.cards);
                app.registerActivityLifecycleCallbacks(callbacks);
            });
            PhoneNfcRuntime runtime = installed.get();
            AtomicReference<Activity> foreground = new AtomicReference<>();
            test.runOnMainSync(() -> {
                Activity activity = new Activity();
                foreground.set(activity);
                backend.flagOnly = true;
                PhoneNfcRuntime.adapterOn();
                check(!runtime.isBusy(), "NFC ready in background must not start recovery");
                runtime.pollingUi.attach(activity);
                runtime.resumeUi(activity);
                PhoneNfcRuntime.adapterOn();
                PhoneNfcRuntime.adapterOn();
            });
            await(test, () -> !runtime.isBusy(), "Foreground NFC ready check");
            check(backend.bootChecks == 1 && backend.restores == 0 && backend.writes == 0,
                    "NFC ready must reconcile only the eligible record, once");
            test.runOnMainSync(() -> runtime.pollingUi.detach(foreground.get()));
            context.startActivity(QuickAccess.launcherIntent(context, first.id));
            await(test, () -> first.id.equals(backend.active) && !runtime.isBusy(), "Router activation");
            check(routerOpened.get() == 1 && mainOpened.get() == 0, "Activation must not open MainActivity");
            await(test, () -> notification(context, 201) != null, "Active session must have a foreground notification");
            job(test, runtime, false, state -> { state.initialize(); return null; }, false);
            check(backend.restores == 1 && first.id.equals(backend.active), "Warm UI startup must retain activation");
            Activity main = test.startActivitySync(new android.content.Intent(context, MainActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            await(test, () -> !runtime.isBusy(), "Opening MainActivity during a background session");
            check(backend.restores == 1 && first.id.equals(backend.active),
                    "Opening the real MainActivity must retain background activation");
            AtomicReference<Activity> pollingActivity = new AtomicReference<>();
            job(test, runtime, false, state -> {
                pollingActivity.set(runtime.pollingUi.acquire(2_000));
                return null;
            }, false);
            check(pollingActivity.get() == main,
                    "The application-owned worker must acquire the resumed Activity for discovery control");
            test.runOnMainSync(() -> checkUidRetryDialog(main));
            int beforeSearch = backend.writes;
            test.runOnMainSync(() -> {
                View root = main.getWindow().getDecorView();
                find(root, v -> context.getString(R.string.search_cards).equals(
                        String.valueOf(v.getContentDescription()))).performClick();
                EditText search = (EditText) find(root, v -> v instanceof EditText);
                search.setText("Background B");
                check(search.hasFocus(), "Filtering must retain the input connection focus");
                check(find(root, v -> v instanceof TextView && ((TextView) v).getText().toString()
                                .equals(context.getString(R.string.search_active_card, first.name, Hex.bytes(first.uid)))) != null,
                        "An active card excluded by the query must remain identifiable");
                View stop = find(root, v -> v instanceof TextView && ((TextView) v).getText().toString()
                        .equals(context.getString(R.string.background_stop)));
                check(stop != null && stop.isEnabled(), "A filtered-out active card must remain stoppable");
                check(first.id.equals(backend.active) && backend.writes == beforeSearch,
                        "Typing a query must not change controller state");
                stop.performClick();
            });
            await(test, () -> backend.active == null && !runtime.isBusy(), "Stop a filtered-out active card");
            check(backend.writes == beforeSearch + 1, "Stop must issue exactly one fake restoration");
            job(test, runtime, true, state -> { state.toggle(first.id); return null; }, false);
            await(test, () -> first.id.equals(backend.active) && !runtime.isBusy(), "Restore fake active session after search check");
            test.runOnMainSync(main::finish);
            await(test, () -> runtime.pollingUi.attached() == null,
                    "Destroyed Activity must detach from polling context");
            check(runtime.pollingUi.acquire(0) == null,
                    "Background work must not reuse a destroyed Activity");
            await(test, main::isDestroyed, "Closing MainActivity");

            await(test, () -> {
                StatusBarNotification current = notification(context, 201);
                return current != null && current.getNotification().actions != null
                        && current.getNotification().actions.length == 1;
            }, "Notification must offer stop");
            StatusBarNotification activeNotification = notification(context, 201);
            activeNotification.getNotification().actions[0].actionIntent.send();
            await(test, () -> backend.active == null && !runtime.isBusy() && !runtime.serviceRunning(),
                    "Notification stop and idle shutdown");

            checkTileChooser(test, runtime, backend);
            check(mainOpened.get() == 1, "The tile chooser must not launch MainActivity");

            CountDownLatch both = new CountDownLatch(2);
            AtomicReference<Throwable> rapidFailure = new AtomicReference<>();
            test.runOnMainSync(() -> {
                PhoneNfcRuntime.Completion<Void> done = (v, error) -> {
                    if (error != null) rapidFailure.set(error);
                    both.countDown();
                };
                runtime.toggle(first.id, done);
                runtime.toggle(first.id, done);
            });
            check(both.await(10, TimeUnit.SECONDS), "Queued toggles must complete");
            check(rapidFailure.get() == null && backend.active == null && backend.restores == 1,
                    "Rapid toggles must execute sequentially against current state");
            await(test, () -> !runtime.serviceRunning(), "Idle service shutdown");

            // Hold the first fake controller operation while all eight service intents arrive.
            // Every tap must retain its toggle, even when result messages are superseded.
            int beforeBurst = backend.writes;
            backend.changeEntered = new CountDownLatch(1);
            backend.allowChange = new CountDownLatch(1);
            for (int i = 0; i < 8; i++) {
                context.startForegroundService(BackgroundNfcService.command(context, first.id, false));
            }
            check(backend.changeEntered.await(5, TimeUnit.SECONDS), "Burst must reach the controller");
            // The controller can enter before NotificationManager publishes the FGS notification.
            await(test, () -> notification(context, 201) != null, "Queued burst foreground notification");
            backend.allowChange.countDown();
            await(test, () -> backend.writes == beforeBurst + 8 && !runtime.isBusy()
                    && !runtime.serviceRunning(), "Eight background toggles and idle shutdown");
            backend.changeEntered = null;
            check(backend.active == null && backend.restores == 1,
                    "An even burst must restore NFC without reinitializing the session");
            // NotificationManager removes the notification asynchronously after service shutdown.
            await(test, () -> notification(context, 201) == null,
                    "Final inactive state must remove foreground feedback");
            check(mainOpened.get() == 1, "Background burst must not open MainActivity");

            int beforeBusy = backend.writes;
            CountDownLatch busy = new CountDownLatch(2);
            AtomicReference<Throwable> rejected = new AtomicReference<>();
            test.runOnMainSync(() -> {
                runtime.setReaderBusy(true);
                runtime.toggle(first.id, (v, error) -> { rejected.set(error); busy.countDown(); });
                runtime.submit(true, state -> { state.change(null, false); return null; }, (v, error) -> {
                    if (!(error instanceof PhoneNfcSession.Failure)) {
                        throw new AssertionError("Notification stop must also respect reader mode");
                    }
                    busy.countDown();
                });
                runtime.setReaderBusy(false);
            });
            check(busy.await(5, TimeUnit.SECONDS), "Reader conflict must finish");
            check(rejected.get() instanceof PhoneNfcSession.Failure && backend.writes == beforeBusy,
                    "Reader mode must reject quick actions before controller writes");

            job(test, runtime, true, state -> { state.toggle(first.id); return null; }, false);
            backend.fail = true;
            job(test, runtime, true, state -> { state.beforeReplace(); CardStore.replaceAll(context, List.of());
                return null; }, true);
            check(CardStore.getCards(context).size() == 2 && first.id.equals(backend.active) && backend.pending,
                    "Failed restoration must preserve cards and recovery state");
            check(notification(context, 201) != null, "Failed restoration must keep foreground control available");

            int beforeOff = backend.writes;
            test.runOnMainSync(() -> PhoneNfcRuntime.adapterOff(false));
            await(test, () -> !runtime.isBusy() && backend.active == null, "Adapter invalidation");
            check(backend.pending && backend.writes == beforeOff, "Adapter-off broadcast must retain snapshots without writes");
            backend.fail = false;
            job(test, runtime, true, state -> { state.toggle(second.id); return null; }, false);
            check(backend.restores == 2 && second.id.equals(backend.active), "Next explicit action must restore before activation");
            check(mainOpened.get() == 1, "Ordinary background actions must not open MainActivity");
            // Let the preceding burst drain so Android accepts the synthetic stale notification below.
            Thread.sleep(1500);
            backend.retryId = "fake-uid-retry";
            test.runOnMainSync(runtime::refresh);
            await(test, () -> {
                StatusBarNotification current = notification(context, 201);
                return current != null && current.getNotification().actions != null
                        && current.getNotification().actions.length == 1
                        && current.getNotification().actions[0].actionIntent.isActivity();
            }, "UID retry Stop must launch a foreground Activity");
            // Simulate System UI retaining the old service action when the final update was dropped.
            context.getSystemService(NotificationManager.class).notify(201, activeNotification.getNotification());
            await(test, () -> {
                StatusBarNotification current = notification(context, 201);
                return current != null && current.getNotification().actions != null
                        && current.getNotification().actions.length == 1
                        && current.getNotification().actions[0].actionIntent.isForegroundService();
            }, "Reproduce stale service Stop");
            await(test, () -> {
                StatusBarNotification current = notification(context, 201);
                return current != null && current.getNotification().actions != null
                        && current.getNotification().actions.length == 1
                        && current.getNotification().actions[0].actionIntent.isActivity();
            }, "Repair stale UID retry Stop");
            int beforeRetryStop = backend.writes;
            notification(context, 201).getNotification().actions[0].actionIntent.send(context, 0,
                    null, null, null, null, android.app.ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle());
            await(test, () -> mainOpened.get() == 2 && backend.active == null && !runtime.isBusy()
                    && !runtime.serviceRunning(), "UID retry Stop opens Emula and restores the active session");
            check(backend.writes == beforeRetryStop + 1, "Only one restoration after UID retry Stop");
            test.runOnMainSync(() -> checkTimerDialog(runtime.pollingUi.attached(), settings, true));
            test.runOnMainSync(() -> checkTimerDialog(runtime.pollingUi.attached(), settings, false));
            test.runOnMainSync(() -> checkTimerOff(runtime.pollingUi.attached(), settings, true));
            test.runOnMainSync(() -> checkTimerOff(runtime.pollingUi.attached(), settings, false));
            test.runOnMainSync(() -> checkTimerDialog(runtime.pollingUi.attached(), settings, false));
            test.runOnMainSync(() -> runtime.pollingUi.attached().finish());
            await(test, () -> runtime.pollingUi.attached() == null, "Close UID retry Stop activity");
            int beforeTimed = backend.writes;
            context.startActivity(QuickAccess.launcherIntent(context, first.id));
            await(test, () -> {
                StatusBarNotification posted = notification(context, 201);
                if (posted == null || !first.id.equals(backend.active) || runtime.isBusy()) return false;
                Notification ongoing = posted.getNotification();
                return ongoing.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
                        && ongoing.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
                        && ongoing.actions != null && ongoing.actions.length == 1;
            }, "Timed shortcut must show a countdown with Stop");
            PhoneAutoStop.Alarm alarm = runtime.session.autoStop.pending();
            check(alarm != null && alarm.equals(new PhoneStopAlarm.Scheduler(context).saved()),
                    "Backup must carry the same activation token and elapsed deadline");
            settings.edit().remove(PhoneStopAlarm.SECONDS).apply();
            await(test, () -> backend.active == null && !runtime.isBusy() && !runtime.serviceRunning(),
                    "Changing the setting must preserve the existing timer until expiry");
            check(backend.writes == beforeTimed + 2 && new PhoneStopAlarm.Scheduler(context).saved() == null,
                    "Timed activation must restore exactly once and retire the backup");
            job(test, runtime, true, state -> { state.change(second.id, false); return null; }, false);
            test.runOnMainSync(() -> runtime.autoStop(alarm.id(), null));
            check(runtime.session.autoStop.pending() == null && second.id.equals(backend.active)
                    && backend.writes == beforeTimed + 3, "A stale timer must not stop a newer card");
            job(test, runtime, true, state -> { state.change(null, false); return null; }, false);
            await(test, () -> !runtime.serviceRunning(), "Stop before recovery check");
            job(test, runtime, true, state -> { state.toggle(first.id); return null; }, false);
            backend.fail = true;
            job(test, runtime, true, state -> { state.change(null, false); return null; }, true);
            // Simulate loss of the active session while a recovery snapshot remains.
            test.runOnMainSync(() -> PhoneNfcRuntime.adapterOff(false));
            await(test, () -> !runtime.isBusy() && notification(context, 203) != null, "Recovery alert");
            android.app.Notification alert = notification(context, 203).getNotification();
            check(backend.pending && backend.active == null && alert.actions.length == 2,
                    "Unverified stop must offer retry and diagnostics instead of an active card");
            check(context.getString(R.string.nfc_retry).contentEquals(alert.actions[0].title),
                    "First recovery action must retry restoration");
            backend.fail = false;
            int beforeRetry = backend.restores;
            alert.actions[0].actionIntent.send();
            await(test, () -> !runtime.isBusy() && !backend.pending && !runtime.serviceRunning()
                    && notification(context, 203) == null, "Retry restores and removes the alert");
            check(backend.restores == beforeRetry + 1, "Retry must restore exactly once");
            check(mainOpened.get() == 2, "Background retry must not open another Activity");
            await(test, () -> !runtime.serviceRunning(), "Stop before foreground-only trial");
            backend.requiredWindow = runtime.pollingUi;
            settings.edit().putInt(PhoneStopAlarm.SECONDS, 3).apply();
            int beforeWindow = backend.writes;
            context.startActivity(QuickAccess.launcherIntent(context, first.id));
            await(test, () -> runtime.pollingUi.attached() instanceof TimedCardActivity
                    && first.id.equals(backend.active) && !runtime.isBusy(), "Compact window for a timed shortcut");
            await(test, () -> backend.active == null && runtime.pollingUi.attached() == null
                    && !runtime.serviceRunning(), "Expiry restores NFC and dismisses the window");
            check(backend.writes == beforeWindow + 2 && mainOpened.get() == 2,
                    "Timed shortcut must restore once without opening the whole card list");
            context.startActivity(TimedCardActivity.launch(context, null));
            await(test, () -> runtime.pollingUi.attached() instanceof TimedCardActivity
                    && first.id.equals(backend.active) && !runtime.isBusy(), "Timed tile uses the selected card");
            test.runOnMainSync(() -> runtime.pollingUi.attached().moveTaskToBack(true));
            await(test, () -> runtime.pollingUi.attached() == null && runtime.session.autoStop.pending() != null
                    && runtime.session.autoStop.due(runtime.session.autoStop.pending().id())
                    && !runtime.isBusy() && notification(context, 201) != null
                    && context.getString(R.string.auto_stop_open).contentEquals(
                        notification(context, 201).getNotification().extras.getCharSequence(Notification.EXTRA_TEXT)),
                    "Leaving early must defer a foreground-only Stop");
            check(backend.writes == beforeWindow + 3, "No blind restore without focus");
            notification(context, 201).getNotification().actions[0].actionIntent.send(context, 0,
                    null, null, null, null, android.app.ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle());
            await(test, () -> backend.active == null && runtime.pollingUi.attached() == null
                    && !runtime.serviceRunning(), "Notification action must restore and close only its window");
            check(backend.writes == beforeWindow + 4 && mainOpened.get() == 2,
                    "A deferred timeout and notification must share one restoration");
            settings.edit().putInt(PhoneStopAlarm.SECONDS, 30).apply();
            context.startActivity(QuickAccess.launcherIntent(context, first.id));
            await(test, () -> runtime.pollingUi.attached() instanceof TimedCardActivity
                    && first.id.equals(backend.active) && !runtime.isBusy(), "Window ready for early Stop");
            test.runOnMainSync(() -> {
                View root = runtime.pollingUi.attached().getWindow().getDecorView();
                View stop = find(root, v -> v instanceof TextView text
                        && text.getText().toString().equals(context.getString(R.string.background_stop)));
                check(stop != null && stop.isEnabled(), "Timer window offers Stop");
                stop.performClick();
            });
            await(test, () -> backend.active == null && runtime.pollingUi.attached() == null
                    && !runtime.serviceRunning(), "Stop restores early and closes the timer");
            check(backend.writes == beforeWindow + 6 && runtime.session.autoStop.pending() == null,
                    "Early Stop cancels the scheduled restoration");
            settings.edit().putInt(PhoneStopAlarm.SECONDS, 3).apply();
            context.startActivity(QuickAccess.launcherIntent(context, first.id));
            await(test, () -> runtime.pollingUi.attached() instanceof TimedCardActivity
                    && first.id.equals(backend.active) && !runtime.isBusy(), "Window ready for failure check");
            backend.fail = true;
            await(test, () -> backend.pending && !runtime.isBusy(), "Simulated restoration failed");
            test.runOnMainSync(() -> {
                Activity window = runtime.pollingUi.attached();
                check(window instanceof TimedCardActivity && !window.isFinishing(),
                        "A failed restoration must leave the window visible");
                View close = find(window.getWindow().getDecorView(), v -> v instanceof TextView text
                        && text.getText().toString().equals(context.getString(R.string.action_close)));
                check(close != null && close.isEnabled(), "A failed restoration offers Close");
                close.performClick();
            });
            await(test, () -> runtime.pollingUi.attached() == null, "Close failure message");
            check(backend.writes == beforeWindow + 8 && backend.pending && runtime.session.autoStop.pending() == null,
                    "Closing a failure must preserve recovery without replaying Stop");
            backend.fail = false;
            test.runOnMainSync(() -> PhoneNfcRuntime.adapterOff(false));
            checkForegroundRetry(test, runtime, backend, mainOpened);
            backend.requiredWindow = null;
            settings.edit().remove(PhoneStopAlarm.SECONDS).apply();
            checkAutoStop(test, runtime, first);
            checkEmptyTileChooser(test, runtime, prefs, mainOpened);
        } finally {
            PhoneNfcRuntime runtime = installed.get();
            if (runtime != null) {
                // Release the fake controller even if a preceding assertion failed, so cleanup
                // cannot hide that failure behind another queued-work timeout.
                if (backend.allowChange != null) backend.allowChange.countDown();
                backend.changeEntered = null;
                backend.fail = false;
                backend.requiredWindow = null;
                job(test, runtime, true, state -> { state.change(null, false); return null; }, false);
                await(test, () -> !runtime.serviceRunning(), "Cleanup service shutdown");
                test.runOnMainSync(() -> {
                    if (noticeSeen) settings.edit().putBoolean(AutoStopDialog.NOTICE_SEEN, true).apply();
                    else settings.edit().remove(AutoStopDialog.NOTICE_SEEN).apply();
                    if (saved) settings.edit().putInt(PhoneStopAlarm.SECONDS, originalSeconds).apply();
                    else settings.edit().remove(PhoneStopAlarm.SECONDS).apply();
                    app.unregisterActivityLifecycleCallbacks(callbacks);
                    CardSession.clearActiveCard();
                    SharedPreferences.Editor edit = prefs.edit();
                    if (originalCards == null) edit.remove("cards"); else edit.putString("cards", originalCards);
                    edit.commit();
                    PhoneNfcRuntime.restoreAfterTest(previous.get());
                });
            }
            test.getUiAutomation().dropShellPermissionIdentity();
        }
    }

    private static void checkTileChooser(Instrumentation test, PhoneNfcRuntime runtime, Backend backend)
            throws Exception {
        Context context = test.getTargetContext();
        String original = QuickAccess.selectedTileCard(context);
        int before = backend.writes;
        try {
            SavedCard first = backend.cards.get(0), second = backend.cards.get(1);
            Intent preferences = new Intent(TileService.ACTION_QS_TILE_PREFERENCES)
                    .setClass(context, CardTilePreferencesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            selectTileCard(test, preferences, second);
            check(second.id.equals(QuickAccess.selectedTileCard(context)) && backend.writes == before,
                    "Long press only saves the tile choice");

            selectTileCard(test, CardTilePreferencesActivity.chooseIntent(context, true), first);
            await(test, () -> first.id.equals(backend.active) && !runtime.isBusy(), "Activate from the chooser");
            check(first.id.equals(QuickAccess.selectedTileCard(context)) && backend.writes == before + 1,
                    "Choosing from an unset tile must save and activate exactly once");
            job(test, runtime, true, state -> { state.change(null, false); return null; }, false);
            await(test, () -> !runtime.serviceRunning(), "Stop the simulated tile activation");
            checkTileChooserModes(test);
        } finally {
            context.getSharedPreferences(QuickAccess.PREFS, Context.MODE_PRIVATE).edit()
                    .putString("last_card", original).apply();
        }
    }

    private static void selectTileCard(Instrumentation test, Intent intent, SavedCard card) throws Exception {
        Activity chooser = test.startActivitySync(intent);
        test.runOnMainSync(() -> {
            WindowManager.LayoutParams params = chooser.getWindow().getAttributes();
            check(params.gravity == Gravity.CENTER && params.y == 0,
                    "Tile chooser window must stay centered without shifting to the top");
            check((params.getFitInsetsTypes() & WindowInsets.Type.ime()) != 0,
                    "Tile chooser window must fit IME insets");
            WindowMetrics metrics = chooser.getWindowManager().getCurrentWindowMetrics();
            Insets safe = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int maxHeight = Math.max(1, Math.min(metrics.getBounds().height() - safe.top - safe.bottom
                    - AppDialogs.dp(chooser, 36), AppDialogs.dp(chooser, 720)));
            check(params.height < maxHeight,
                    "Two-card tile chooser must measure shorter than the maximum dialog height");
            View root = chooser.getWindow().getDecorView();
            EditText search = (EditText) find(root, view -> view instanceof EditText);
            search.setText(card.name);
            View row = find(root, view -> String.valueOf(view.getContentDescription()).startsWith(card.name + ","));
            check(row != null && row.performClick(), "Select the matching card from the floating chooser");
        });
        await(test, chooser::isDestroyed, "Closing the tile chooser");
    }

    private static void checkTileChooserModes(Instrumentation test) throws Exception {
        Context context = test.getTargetContext();
        List<SavedCard> cards = CardStore.getCards(context);
        Activity host = test.startActivitySync(new Intent(TileService.ACTION_QS_TILE_PREFERENCES)
                .setClass(context, CardTilePreferencesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AtomicReference<TileCardChooser.Content> contentRef = new AtomicReference<>();
        AtomicReference<Dialog> dialogRef = new AtomicReference<>();
        try {
            test.runOnMainSync(() -> {
                TileCardChooser.Content content = TileCardChooser.build(host, cards, cards.get(0).id,
                        "", q -> {}, c -> {}, () -> {});
                contentRef.set(content);
                Dialog dialog = new Dialog(host);
                dialogRef.set(dialog);
                dialog.setContentView(content.panel());
                dialog.show();
            });
            TileCardChooser.Content content = contentRef.get();
            await(test, () -> content.panel().isAttachedToWindow() && content.search().isAttachedToWindow(),
                    "Attach chooser content for mode checks");
            test.runOnMainSync(() -> {
                EditText input = (EditText) find(content.search(), view -> view instanceof EditText);
                check(input != null && input.isAttachedToWindow(), "Search input must be attached");
                AtomicInteger detachments = new AtomicInteger();
                View.OnAttachStateChangeListener watch = new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View v) {}
                    @Override public void onViewDetachedFromWindow(View v) { detachments.incrementAndGet(); }
                };
                content.search().addOnAttachStateChangeListener(watch);
                input.addOnAttachStateChangeListener(watch);
                try {
                    TileCardChooser.LayoutMode[] modes = {
                            TileCardChooser.LayoutMode.NORMAL,
                            TileCardChooser.LayoutMode.SIDE_BY_SIDE_STACKED,
                            TileCardChooser.LayoutMode.SIDE_BY_SIDE_INLINE,
                            TileCardChooser.LayoutMode.COMPACT_STACKED,
                            TileCardChooser.LayoutMode.NORMAL
                    };
                    for (TileCardChooser.LayoutMode mode : modes) {
                        TileCardChooser.applyMode(host, content, mode);
                        check(content.search().getParent() == content.searchRow(),
                                "Search pill must stay inside searchRow in " + mode);
                        check(content.search().indexOfChild(content.cancel()) == -1,
                                "Cancel button must never be placed inside the search pill in " + mode);
                        boolean compact = mode != TileCardChooser.LayoutMode.NORMAL;
                        boolean sideBySide = mode == TileCardChooser.LayoutMode.SIDE_BY_SIDE_STACKED
                                || mode == TileCardChooser.LayoutMode.SIDE_BY_SIDE_INLINE;
                        check(content.title().getVisibility() == (compact ? View.GONE : View.VISIBLE),
                                "Title visibility mismatch in " + mode);
                        check(content.footer().getVisibility() == (compact ? View.GONE : View.VISIBLE),
                                "Footer visibility mismatch in " + mode);
                        check(content.body().getOrientation()
                                == (sideBySide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL),
                                "Body orientation mismatch in " + mode);
                        View expectedParent = mode == TileCardChooser.LayoutMode.NORMAL ? content.footer()
                                : mode == TileCardChooser.LayoutMode.SIDE_BY_SIDE_STACKED ? content.controls()
                                : content.searchRow();
                        check(content.cancel().getParent() == expectedParent,
                                "Cancel parent mismatch in " + mode);
                    }
                    check(detachments.get() == 0,
                            "Switching chooser layout modes must not detach search or its EditText");
                } finally {
                    content.search().removeOnAttachStateChangeListener(watch);
                    input.removeOnAttachStateChangeListener(watch);
                    dialogRef.get().dismiss();
                }
            });
        } finally {
            test.runOnMainSync(() -> {
                if (dialogRef.get() != null && dialogRef.get().isShowing()) dialogRef.get().dismiss();
                if (!host.isFinishing() && !host.isDestroyed()) host.finish();
            });
            await(test, host::isDestroyed, "Close chooser mode test host");
        }
    }

    private static void checkEmptyTileChooser(Instrumentation test, PhoneNfcRuntime runtime,
            SharedPreferences prefs, AtomicInteger mainOpened) throws Exception {
        Context context = test.getTargetContext();
        String savedCards = prefs.getString("cards", null);
        int beforeOpen = mainOpened.get();
        try {
            test.runOnMainSync(() -> prefs.edit().remove("cards").commit());
            context.startActivity(new Intent(TileService.ACTION_QS_TILE_PREFERENCES)
                    .setClass(context, CardTilePreferencesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            await(test, () -> {
                Activity current = runtime.pollingUi.attached();
                if (!(current instanceof MainActivity)) return false;
                View message = find(current.getWindow().getDecorView(),
                        v -> v instanceof TextView text && text.getVisibility() == View.VISIBLE
                                && context.getString(R.string.quick_add_card_first)
                                        .contentEquals(text.getText()));
                return message != null;
            }, "Empty tile preferences must open MainActivity with the add-card prompt");
            check(mainOpened.get() == beforeOpen + 1, "Open MainActivity once for empty tile preferences");
        } finally {
            Activity current = runtime.pollingUi.attached();
            if (current instanceof MainActivity) {
                test.runOnMainSync(current::finish);
                await(test, () -> runtime.pollingUi.attached() == null, "Close empty-tile MainActivity");
            }
            test.runOnMainSync(() -> {
                SharedPreferences.Editor edit = prefs.edit();
                if (savedCards == null) edit.remove("cards"); else edit.putString("cards", savedCards);
                edit.commit();
            });
        }
    }

    private static void checkForegroundRetry(Instrumentation test, PhoneNfcRuntime runtime,
                                              Backend backend, AtomicInteger opened) throws Exception {
        Context context = test.getTargetContext();
        int beforeOpen = opened.get();
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt == 2) {
                test.runOnMainSync(() -> runtime.pollingUi.attached().moveTaskToBack(true));
                await(test, () -> !runtime.pollingUi.hasFocus(), "Background Emula before retry");
            }
            if (attempt > 0) job(test, runtime, true, state -> { backend.pending = true; return null; }, false);
            await(test, () -> !runtime.isBusy() && notification(context, 203) != null, "Foreground retry alert");
            int before = backend.restores;
            notification(context, 203).getNotification().actions[0].actionIntent.send(context, 0,
                    null, null, null, null, android.app.ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle());
            await(test, () -> runtime.pollingUi.hasFocus() && !backend.pending && !runtime.isBusy()
                    && !runtime.serviceRunning() && notification(context, 203) == null,
                    "Focused restore on attempt " + (attempt + 1));
            check(backend.restores == before + 1, "Exactly one restore per notification");
            check(opened.get() == beforeOpen + 1, "Reuse the existing MainActivity for retries");
        }
        test.runOnMainSync(() -> runtime.pollingUi.attached().finish());
        await(test, () -> runtime.pollingUi.attached() == null, "Close retry screen");
    }

    private static void checkAutoStop(Instrumentation test, PhoneNfcRuntime runtime, SavedCard card)
            throws Exception {
        Context context = test.getTargetContext();
        android.app.PendingIntent previous = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            job(test, runtime, true, state -> { state.armLockCard(card.id); return null; }, false);
            await(test, () -> {
                StatusBarNotification posted = notification(context, 201);
                Notification.Action[] actions = posted == null ? null : posted.getNotification().actions;
                return actions != null && actions.length == 1
                        && context.getString(R.string.nfc_auto_stop).contentEquals(actions[0].title);
            }, "Auto notification offers Stop Auto on attempt " + (attempt + 1));
            android.app.PendingIntent stop = notification(context, 201).getNotification().actions[0].actionIntent;
            check(!stop.equals(previous), "Rearming the same card must create a distinct stop action");
            stop.send();
            await(test, () -> runtime.session.lockCard() == null && !runtime.serviceRunning()
                    && notification(context, 201) == null, "Stop Auto from the notification");
            previous = stop;
        }
    }

    private static void checkTimerOff(Activity activity, SharedPreferences settings, boolean clear) {
        settings.edit().putInt(PhoneStopAlarm.SECONDS, 3600).apply();
        AutoStopButton button = (AutoStopButton) find(activity.getWindow().getDecorView(),
                v -> v instanceof AutoStopButton);
        button.refresh();
        check(activity.getString(R.string.auto_stop_description, activity.getString(R.string.auto_stop_seconds, 99))
                        .contentEquals(button.getContentDescription())
                        && new PhoneStopAlarm.Scheduler(activity).seconds() == 99,
                "The toolbar and next activation must cap legacy settings at 99 seconds");
        Dialog dialog = AutoStopDialog.show(activity);
        View root = dialog.getWindow().getDecorView();
        EditText field = (EditText) find(root, v -> v instanceof EditText);
        check(field.getText().toString().equals("99"), "Show the capped duration");
        check(field.getPaint().measureText("99") <= field.getMeasuredWidth()
                - field.getPaddingLeft() - field.getPaddingRight(), "The maximum duration must fit");
        if (clear) {
            find(root, v -> activity.getString(R.string.auto_stop_clear).contentEquals(
                    String.valueOf(v.getContentDescription()))).performClick();
            check(field.getText().length() == 0 && settings.getInt(PhoneStopAlarm.SECONDS, 0) == 3600,
                    "Clear edits only the draft");
        } else {
            field.setText("0");
        }
        field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        check(!dialog.isShowing() && settings.getInt(PhoneStopAlarm.SECONDS, -1) == 0
                        && settings.getBoolean(AutoStopDialog.NOTICE_SEEN, false),
                "Done with zero or empty input disables the timer without resetting the notice");
    }

    private static void checkTimerDialog(Activity activity, SharedPreferences settings, boolean cancel) {
        boolean seen = settings.getBoolean(AutoStopDialog.NOTICE_SEEN, false);
        settings.edit().remove(PhoneStopAlarm.SECONDS).apply();
        AutoStopButton button = (AutoStopButton) find(activity.getWindow().getDecorView(),
                v -> v instanceof AutoStopButton);
        ViewGroup header = (ViewGroup) button.getParent();
        int position = header.indexOfChild(button);
        check(activity.getString(R.string.search_cards).equals(header.getChildAt(position - 1).getContentDescription())
                && activity.getString(R.string.app_menu).equals(header.getChildAt(position + 1).getContentDescription()),
                "The timer belongs between Search and the app menu");
        Dialog dialog = AutoStopDialog.show(activity);
        View root = dialog.getWindow().getDecorView();
        EditText field = (EditText) find(root, v -> v instanceof EditText);
        View save = find(root, v -> v instanceof TextView text
                && text.getText().toString().equals(activity.getString(R.string.action_save)));
        check(field.getText().length() == 0 && find(root, v -> v instanceof android.widget.RadioGroup) == null,
                "Off uses an empty numeric field without presets");
        field.setText("3");
        check(save.isEnabled(), "A valid duration enables Save");
        save.performClick();
        if (!seen) {
            check(dialog.isShowing() && !settings.contains(PhoneStopAlarm.SECONDS)
                    && ((TextView) save).getText().toString().equals(activity.getString(R.string.action_enable)),
                    "First enable must explain the foreground requirement before saving");
            if (cancel) {
                find(root, v -> v instanceof TextView text && text.getText().toString()
                        .equals(activity.getString(R.string.action_cancel))).performClick();
                check(!dialog.isShowing() && !settings.contains(PhoneStopAlarm.SECONDS)
                        && !settings.getBoolean(AutoStopDialog.NOTICE_SEEN, false),
                        "Cancelling the explanation leaves auto-stop off and the notice available");
                return;
            }
            save.performClick();
        }
        check(settings.getBoolean(AutoStopDialog.NOTICE_SEEN, false), "Remember the first decision");
        check(!dialog.isShowing() && settings.getInt(PhoneStopAlarm.SECONDS, 0) == 3,
                "The duration must be saved");
    }

    private static void checkUidRetryDialog(Activity activity) {
        AtomicInteger kept = new AtomicInteger();
        AtomicInteger retried = new AtomicInteger();
        for (int label : new int[]{0, R.string.uid_keep_active, R.string.uid_allow_raw}) {
            Dialog dialog = AppDialogs.uidRetry(activity, kept::incrementAndGet, retried::incrementAndGet);
            dialog.show();
            if (label == 0) dialog.cancel();
            else {
                View row = find(dialog.getWindow().getDecorView(), v -> v.isClickable()
                        && String.valueOf(v.getContentDescription()).startsWith(activity.getString(label) + ". "));
                check(row != null && row.performClick(), "Reader check choice");
            }
            check(!dialog.isShowing() && kept.get() == (label == 0 ? 0 : 1)
                    && retried.get() == (label == R.string.uid_allow_raw ? 1 : 0),
                    "Only explicit Raw consent can retry");
        }
        Dialog generic = AppDialogs.uidRetry(activity, null, retried::incrementAndGet);
        generic.show();
        generic.cancel();
        check(retried.get() == 1, "Dismissing the standard prompt does not retry");
    }

    private static View find(View root, Predicate<View> match) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (match.test(root)) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), match);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void job(Instrumentation test, PhoneNfcRuntime runtime, boolean hardware,
                            PhoneNfcRuntime.Work<Void> work, boolean expectedFailure) throws Exception {
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<Throwable> result = new AtomicReference<>();
        test.runOnMainSync(() -> runtime.submit(hardware, work, (v, error) -> {
            result.set(error); completed.countDown();
        }));
        check(completed.await(10, TimeUnit.SECONDS), "Queued work must complete");
        check((result.get() != null) == expectedFailure, "Unexpected work result: " + result.get());
    }

    private static void await(Instrumentation test, BooleanSupplier condition, String name) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            AtomicReference<Boolean> ready = new AtomicReference<>(false);
            test.runOnMainSync(() -> ready.set(condition.getAsBoolean()));
            if (ready.get()) return;
            Thread.sleep(40);
        }
        throw new AssertionError("Timeout: " + name);
    }

    private static StatusBarNotification notification(Context context, int id) {
        for (StatusBarNotification item : context.getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (item.getId() == id) return item;
        }
        return null;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
