package dev.dunno.emula;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;

import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;
import java.util.UUID;

public final class WatchCardTileService extends TileService {
    // One confirmed Start can span two tile requests if the first returned the progress layout.
    // Only the serial NFC worker accesses this token.
    private static String startAwaitingLayout;
    private final Handler main = new Handler(Looper.getMainLooper());

    static void refresh(Context context) {
        refresh(context, 0);
    }

    static void refresh(Context context, int tileId) {
        // The updater unbinds asynchronously, after a locale change can destroy the Activity.
        var updater = TileService.getUpdater(context.getApplicationContext());
        if (tileId > 0) updater.requestUpdate(WatchCardTileService.class, tileId);
        else updater.requestUpdate(WatchCardTileService.class);
    }

    @Override protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest request) {
        return CallbackToFutureAdapter.getFuture(result -> {
            WatchNfcRuntime.WORK.execute(() -> {
                try { handle(request, result); }
                catch (RuntimeException failure) { result.setException(failure); }
            });
            return "Emula card tile";
        });
    }

    @Override protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(
            RequestBuilders.ResourcesRequest request) {
        return CallbackToFutureAdapter.getFuture(result -> {
            result.set(WatchTileLayout.resources());
            return "Emula tile resources";
        });
    }

    private void handle(RequestBuilders.TileRequest request,
            CallbackToFutureAdapter.Completer<TileBuilders.Tile> result) {
        int tileId = request.getTileId();
        SharedPreferences prefs = WatchNfcRuntime.tilePreferences(this);
        WatchSessionStore store = new WatchSessionStore(this);
        List<SavedCard> cards = CardStore.getCards(this);
        WatchNfcSession.Pending pending = store.load();
        String selectedId = prefs.getString("card." + tileId, "");
        int selected = 0;
        for (int i = 0; i < cards.size(); i++) {
            if (cards.get(i).id.equals(selectedId)) { selected = i; break; }
        }
        SavedCard card = cards.isEmpty() ? null : cards.get(selected);
        String cardId = card == null ? "" : card.id;
        int seconds = prefs.getInt("seconds." + tileId, 0);
        WatchTileLayout layout = new WatchTileLayout(this, request.getDeviceConfiguration());
        WatchTileAction tap = WatchTileAction.parse(request.getCurrentState().getLastClickableId());
        boolean operated = false;
        if (tap != null && tap.applies(store.revision(), cardId, pending) && store.consumeTap(tap.revision)) {
            switch (tap.kind) {
                case SELECT -> {
                    for (int i = 0; i < cards.size(); i++) {
                        if (cards.get(i).id.equals(tap.target)) {
                            selected = i;
                            card = cards.get(i);
                            prefs.edit().putString("card." + tileId, card.id).apply();
                            break;
                        }
                    }
                }
                case TIMER -> {
                    seconds = WatchTileAction.nextDuration(seconds);
                    prefs.edit().putInt("seconds." + tileId, seconds).apply();
                }
                case START, STOP -> {
                    operated = true;
                    // A fast NFC call can return the final layout in this request. A slow one
                    // must release the renderer before its ten-second response deadline.
                    Runnable progress = () -> result.set(layout.working(tap.kind == WatchTileAction.Kind.START));
                    main.postDelayed(progress, 1200);
                    try {
                        if (tap.kind == WatchTileAction.Kind.START) prefs.edit().putInt("lastStartTile", tileId).apply();
                        operate(tap, card, seconds, store, pending);
                        pending = store.load();
                    } finally {
                        main.removeCallbacks(progress);
                    }
                }
            }
        }
        String next = cards.size() <= 1 ? null : cards.get((selected + 1) % cards.size()).id;
        SavedCard activeCard = null;
        if (pending != null) {
            for (SavedCard saved : cards) if (saved.id.equals(pending.cardId)) { activeCard = saved; break; }
        }
        long revision = store.revision();
        boolean delivered = result.set(layout.cards(card, activeCard, next, pending, revision, seconds,
                prefs.getString("error", "")));
        if (delivered && operated && pending != null && tap.kind == WatchTileAction.Kind.START) {
            WatchStopAlarm.activeTileDelivered(pending, seconds);
        }
        if (pending == null) {
            startAwaitingLayout = null;
            if (delivered) WatchStopAlarm.idleTileDelivered(tileId, revision);
        } else if (delivered && pending.active && pending.timerId.equals(startAwaitingLayout)
                && tileId == prefs.getInt("lastStartTile", -1)) {
            startAwaitingLayout = null;
            if (SystemClock.elapsedRealtime() < pending.stopAtElapsed) {
                TouchFeedback.play(this, VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            }
        }
        if (operated) refresh(this, tileId);
    }

    private void operate(WatchTileAction tap, SavedCard card, int seconds, WatchSessionStore store,
            WatchNfcSession.Pending pending) {
        Context context = getApplicationContext();
        StringBuilder evidence = new StringBuilder();
        Exception problem = null;
        String timerId = "";
        WatchNfcSession session = new WatchNfcSession(store, new WatchHardwareBackend(context, evidence),
                Build.FINGERPRINT);
        try {
            if (tap.kind == WatchTileAction.Kind.STOP) {
                WatchNfcRuntime.requireBackgroundStop(context, pending.path);
                session.restore();
            } else {
                WatchNfcRuntime.requireNfc(context, NfcAdapter.getDefaultAdapter(context));
                KeyguardManager keyguard = getSystemService(KeyguardManager.class);
                if (keyguard != null && keyguard.isDeviceLocked()) {
                    throw new IllegalStateException(getString(R.string.tile_unlock));
                }
                WatchNfcSession.Path path = WatchNfcRuntime.path(context);
                boolean consent = WatchNfcRuntime.hasRawConsent(context);
                if (path == null || (path.requiresRawConsent() && !consent)) {
                    throw new IllegalStateException(getString(R.string.tile_foreground));
                }
                timerId = seconds == 0 ? "" : UUID.randomUUID().toString();
                long deadline = seconds == 0 ? 0 : SystemClock.elapsedRealtime() + seconds * 1000L;
                session.activate(card.id, card.uid, card.sak, path, consent, timerId, deadline);
            }
        } catch (Exception failure) {
            problem = failure instanceof WatchUiError.Condition condition
                    && condition.kind == WatchUiError.SAK_REQUIRES_RAW
                    ? new IllegalStateException(getString(R.string.card_sak_requires_raw), failure) : failure;
        }
        if (tap.kind == WatchTileAction.Kind.STOP) {
            WatchNfcRuntime.recordStopResult(this, "TILE STOP", evidence, problem);
        } else {
            WatchNfcRuntime.recordTileResult(this, "TILE START", evidence, problem);
        }
        WatchNotification.sync(context);
        if (problem == null && !timerId.isEmpty()) {
            startAwaitingLayout = timerId;
        } else if (problem == null) {
            int effect = tap.kind == WatchTileAction.Kind.START ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_TICK;
            TouchFeedback.play(context, VibrationEffect.createPredefined(effect));
        }
    }
}
