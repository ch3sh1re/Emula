package dev.dunno.emula;

import org.junit.Test;
import static org.junit.Assert.*;

public class WatchTileActionTest {
    @Test public void passiveRefreshAndInvalidIdsHaveNoAction() {
        for (String id : new String[]{"", "open", "START:invalid:a", "START:0:", "OTHER:2:a"}) {
            assertNull(WatchTileAction.parse(id));
        }
    }

    @Test public void replayAndStaleCardSelectionCannotStartOrStopAnotherSession() {
        WatchTileAction start = new WatchTileAction(WatchTileAction.Kind.START, 3, "card:a");
        WatchTileAction fromHost = WatchTileAction.parse(start.id());
        assertTrue(fromHost.applies(3, "card:a", null));
        assertFalse(fromHost.applies(3, "card:b", null));
        assertFalse(fromHost.applies(4, "card:a", null));
        WatchNfcSession.Pending active = new WatchNfcSession.Pending(WatchNfcSession.Path.OEM,
                "fw", "", "card:a", true);
        assertFalse(fromHost.applies(3, "card:a", active));
        WatchTileAction stop = new WatchTileAction(WatchTileAction.Kind.STOP, 7, "card:a");
        assertTrue(stop.applies(7, "", active)); // An active, deleted card can still be stopped.
        assertFalse(stop.applies(7, "card:a", null));
        assertFalse(stop.applies(8, "card:a", active));
    }

    @Test public void profileChangeRequiresCurrentIdleTileUnlockedWatch7AndFirmwareConsent() {
        WatchTileAction tap = WatchTileAction.parse("PROFILE:12:card");
        WatchNfcSession.Pending pending = new WatchNfcSession.Pending(
                WatchNfcSession.Path.WATCH_NFC_A, "fw", "snapshot", "card", false);
        assertTrue(tap.applies(12, "card", null));
        assertFalse(tap.applies(13, "card", null));
        assertFalse(tap.applies(12, "other", null));
        assertFalse(tap.applies(12, "card", pending));
        assertTrue(WatchTileAction.canChangeProfile(true, true, false, null));
        assertFalse(WatchTileAction.canChangeProfile(false, true, false, null));
        assertFalse(WatchTileAction.canChangeProfile(true, false, false, null));
        assertFalse(WatchTileAction.canChangeProfile(true, true, true, null));
        assertFalse(WatchTileAction.canChangeProfile(true, true, false, pending));
    }

    @Test public void timerIsOptionalAndOnlyChangesWhileIdle() {
        int seconds = 0;
        for (int expected : new int[]{3, 5, 10, 30, 0}) {
            seconds = WatchTileAction.nextDuration(seconds);
            assertEquals(expected, seconds);
        }
        WatchTileAction timer = new WatchTileAction(WatchTileAction.Kind.TIMER, 1, "a");
        assertFalse(timer.applies(1, "a", new WatchNfcSession.Pending(
                WatchNfcSession.Path.RAW, "fw", "original", "a", false)));
    }

    @Test public void cachedStartAfterDeadlineRequiresTheOriginalSessionToHaveEnded() {
        long activeRevision = 10;
        WatchTileAction cached = new WatchTileAction(WatchTileAction.Kind.START, activeRevision + 1, "a");
        WatchNfcSession.Pending active = new WatchNfcSession.Pending(WatchNfcSession.Path.OEM,
                "fw", "", "a", true, "alarm", 1000);
        assertFalse(cached.applies(activeRevision, "a", active));
        assertFalse(cached.applies(activeRevision + 1, "a", active));
        assertTrue(cached.applies(activeRevision + 1, "a", null));
        assertFalse(cached.applies(activeRevision + 1, "b", null));
        assertFalse(cached.applies(activeRevision + 2, "a", null));
    }

    @Test public void coarseTileClockRoundsExpiryUpToAWholeSecond() {
        assertEquals(10000L, WatchTileLayout.displayStopMillis(10000L));
        assertEquals(11000L, WatchTileLayout.displayStopMillis(10001L));
        assertEquals(11000L, WatchTileLayout.displayStopMillis(10999L));
    }

    @Test public void delayedPresentationCannotPostponeFeedbackBeyondOneDisplaySecond() {
        assertEquals(250L, WatchTileLayout.feedbackDelayMillis(5000, 5300, 5050));
        assertEquals(950L, WatchTileLayout.feedbackDelayMillis(5000, 9000, 5050));
        assertEquals(0L, WatchTileLayout.feedbackDelayMillis(5000, 5000, 5050));
        assertEquals(0L, WatchTileLayout.feedbackDelayMillis(5000, 5300, 6200));
    }
}
