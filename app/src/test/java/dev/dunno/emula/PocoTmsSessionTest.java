package dev.dunno.emula;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class PocoTmsSessionTest {
    private static final PocoTmsConfig IDLE = PocoTmsConfig.idle("08000000");
    private static final PocoTmsConfig CARD = PocoTmsConfig.forCard(new byte[]{1, 2, 3, 5});
    private static final PocoTmsConfig OTHER = new PocoTmsConfig(4, 0, 0x20, "01020304");

    private final List<String> report = new ArrayList<>();
    private final Journal journal = new Journal();
    private final Controller controller = new Controller();
    private final PocoTmsSession session = new PocoTmsSession("firmware", journal, controller, report::add);

    private static class Journal implements PocoTmsSession.Journal {
        PocoTmsSession.Original saved;
        boolean failSave;
        @Override public PocoTmsSession.Original pending() { return saved; }
        @Override public void save(PocoTmsSession.Original original) {
            if (failSave) throw new IllegalStateException("disk");
            saved = original;
        }
        @Override public void clear() { saved = null; }
    }

    private class Controller implements PocoTmsSession.Controller {
        PocoTmsConfig current = IDLE;
        PocoTmsConfig afterStart;
        PocoTmsConfig afterStop = IDLE;
        int reads, starts, stops;
        boolean rejectStart, rejectStop, failingRead;

        @Override public PocoTmsConfig read() {
            reads++;
            if (failingRead) throw new IllegalStateException("Disconnected");
            return current;
        }
        @Override public boolean enable(PocoTmsConfig card) {
            assertNotNull("Save before writing", journal.saved);
            starts++;
            assertEquals(card, journal.saved.requested());
            current = afterStart == null ? card : afterStart;
            return !rejectStart;
        }
        @Override public boolean disable() {
            assertNotNull("Keep the record until verified", journal.saved);
            stops++;
            if (rejectStop) return false;
            current = afterStop;
            return true;
        }
    }

    @Test public void allSavedUidLengthsAreReadBackAndRestored() throws Exception {
        for (String uid : List.of("12345678", "04112233445566", "04112233445566778899")) {
            PocoTmsConfig requested = PocoTmsConfig.forCard(PocoTmsConfig.HEX.parseHex(uid));
            session.activate(requested);
            assertEquals(requested, journal.saved.requested());
            assertEquals(requested, controller.current);
            session.restore();
            assertEquals(IDLE, controller.current);
            assertNull(journal.saved);
        }
    }

    @Test public void rejectsExistingCustomProfileBeforeWriting() {
        controller.current = OTHER;
        assertThrows(IllegalStateException.class, () -> session.activate(CARD));
        assertNull(journal.saved);
        assertEquals(0, controller.starts + controller.stops);
    }

    @Test public void activationRequiresReadbackAndDurableOriginal() {
        controller.failingRead = true;
        assertThrows(IllegalStateException.class, () -> session.activate(CARD));
        controller.failingRead = false;
        journal.failSave = true;
        assertThrows(IllegalStateException.class, () -> session.activate(CARD));
        assertEquals(0, controller.starts + controller.stops);
    }

    @Test public void activateThenRestoreAfterReopen() throws Exception {
        session.activate(CARD);
        assertEquals(CARD, controller.current);
        assertEquals(IDLE, journal.saved.config());
        assertThrows(IllegalStateException.class, () -> session.activate(CARD));
        new PocoTmsSession("firmware", journal, controller, report::add).restore();
        assertEquals(IDLE, controller.current);
        assertNull(journal.saved);
        session.restore();
        assertEquals(1, controller.stops);
    }

    @Test public void ambiguousActivationIsRestoredThroughOfficialDisable() {
        controller.rejectStart = true;
        assertThrows(IllegalStateException.class, () -> session.activate(CARD));
        assertEquals(1, controller.stops);
        assertNull(journal.saved);
        assertTrue(report.stream().anyMatch(s -> s.contains("Activation failed")));
        assertTrue(report.stream().anyMatch(s -> s.contains("original controller profile verified")));
    }

    @Test public void unconfirmedEnableAndFailedRestoreRemainReportableAndRetryable() throws Exception {
        controller.afterStart = IDLE;
        controller.rejectStop = true;
        Exception failure = assertThrows(IllegalStateException.class, () -> session.activate(CARD));
        assertTrue(failure.getMessage().contains("selected card"));
        assertEquals(1, failure.getSuppressed().length);
        assertNotNull(journal.saved);
        controller.rejectStop = false;
        session.restore();
        assertEquals(2, controller.stops);
        assertNull(journal.saved);
    }

    @Test public void stopRequiresExactOriginalReadback() throws Exception {
        session.activate(CARD);
        controller.afterStop = PocoTmsConfig.idle("");
        assertThrows(IllegalStateException.class, session::restore);
        assertNotNull(journal.saved);
        assertTrue(journal.saved.disableAcknowledged());
        controller.current = IDLE;
        session.restore();
        assertNull(journal.saved);
        assertEquals(1, controller.stops);
    }

    @Test public void stopPreservesThirdPartyProfileAndChangedFirmware() throws Exception {
        session.activate(CARD);
        PocoTmsSession updated = new PocoTmsSession("different", journal, controller, report::add);
        assertThrows(IllegalStateException.class, updated::restore);
        controller.current = OTHER;
        assertThrows(IllegalStateException.class, session::restore);
        assertEquals(0, controller.stops);
        assertNotNull(journal.saved);
    }

    @Test public void lossOfServiceDuringStopRetainsRecovery() throws Exception {
        session.activate(CARD);
        controller.failingRead = true;
        assertThrows(IllegalStateException.class, session::restore);
        assertNotNull(journal.saved);
        assertEquals(0, controller.stops);
    }
}
