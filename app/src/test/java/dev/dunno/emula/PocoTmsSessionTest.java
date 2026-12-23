package dev.dunno.emula;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class PocoTmsSessionTest {
    private static final PocoTmsConfig IDLE = PocoTmsConfig.idle("08000000");
    private static final PocoTmsConfig CARD = PocoTmsConfig.forCard(new byte[]{1, 2, 3, 5});
    private static final PocoTmsConfig OTHER = new PocoTmsConfig(4, 0, 0x20, "01020306");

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
        String model = "TMS-THN31-03";
        PocoTmsConfig current = IDLE;
        PocoTmsConfig repeat;
        PocoTmsConfig afterStart;
        PocoTmsConfig afterStop = IDLE;
        int reads, starts, stops;
        boolean rejectStart, rejectStop, failingRead, failRepeat;

        @Override public String modelName() { return model; }
        @Override public PocoTmsConfig read() {
            reads++;
            if (failingRead || (reads == 2 && failRepeat)) throw new IllegalStateException("Disconnected");
            if (reads == 2 && repeat != null) return repeat;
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

    @Test public void lapisConfirmsEvenStockIdleAndRepeatsBeforeTheWrite() throws Exception {
        assertThrows(PocoTmsSession.TrialConsentRequired.class, () -> session.activate(CARD, false, true));
        assertEquals(2, controller.reads);
        assertNull(journal.saved);
        assertEquals(0, controller.starts);
        session.activate(CARD, true, true);
        assertEquals(5, controller.reads);
        assertEquals(IDLE, journal.saved.config());
        assertEquals(CARD, controller.current);
        session.restore();
        assertNull(journal.saved);
        assertEquals(IDLE, controller.current);
    }

    @Test public void lapisRejectsChangedOrUnrecognizedProfilesEvenWithApproval() {
        controller.repeat = OTHER;
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, true, true));
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        controller.model = "TMS-THN31-02";
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, true, true));
        assertEquals(0, controller.starts + controller.stops);
        assertNull(journal.saved);
    }

    @Test public void allSavedUidLengthsAreReadBackAndRestored() throws Exception {
        for (String uid : List.of("12345678", "04112233445566", "04112233445566778899")) {
            PocoTmsConfig requested = PocoTmsConfig.forCard(PocoTmsConfig.HEX.parseHex(uid));
            session.activate(requested, false);
            assertEquals(requested, journal.saved.requested());
            assertEquals(requested, controller.current);
            session.restore();
            assertEquals(IDLE, controller.current);
            assertNull(journal.saved);
        }
    }

    @Test public void trialActivatesTheSelectedCardAndRestoresTheExactOriginal() throws Exception {
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        controller.afterStop = controller.current;
        assertThrows(PocoTmsSession.TrialConsentRequired.class, () -> session.activate(CARD, false));
        assertNull(journal.saved);
        assertEquals(0, controller.starts + controller.stops);
        for (String uid : List.of("12345678", "04112233445566", "04112233445566778899")) {
            PocoTmsConfig requested = PocoTmsConfig.forCard(PocoTmsConfig.HEX.parseHex(uid));
            session.activate(requested, true);
            assertEquals(requested, controller.current);
            assertEquals(PocoTmsConfig.THN31_03_BASELINE, journal.saved.config());
            assertEquals(requested, journal.saved.requested());
            new PocoTmsSession("firmware", journal, controller, report::add).restore();
            assertEquals(PocoTmsConfig.THN31_03_BASELINE, controller.current);
            assertNull(journal.saved);
        }
        assertEquals(3, controller.starts);
        assertEquals(3, controller.stops);
    }

    @Test public void approvalCannotAuthorizeAnotherChipProfileOrUnstableRead() {
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        controller.model = "TMS-THN31-02";
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, true));
        controller.model = "TMS-THN31-03";
        controller.reads = 0;
        controller.repeat = new PocoTmsConfig(4, 1, 0x20, "01020304");
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, true));
        controller.current = controller.repeat;
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, true));
        controller.current = OTHER;
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, true));
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        assertThrows(IllegalStateException.class, () -> session.activate(controller.current, true));
        assertEquals(0, controller.starts + controller.stops);
        assertNull(journal.saved);
    }

    @Test public void acceptedStopWithAnotherProfileKeepsSnapshotAndOnlyRechecks() throws Exception {
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        session.activate(CARD, true);
        controller.afterStop = IDLE;
        assertThrows(IllegalStateException.class, session::restore);
        assertTrue(journal.saved.disableAcknowledged());
        assertEquals(PocoTmsConfig.THN31_03_BASELINE, journal.saved.config());
        assertTrue(report.contains("After Stop · 04 00 20, 08 00 00 00 marker"));
        controller.current = OTHER;
        assertThrows(IllegalStateException.class, session::restore);
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        session.restore();
        assertNull(journal.saved);
        assertEquals(1, controller.stops);
    }

    @Test public void stopCanBeRetriedWhenTheSelectedCardIsStillConfigured() throws Exception {
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        session.activate(CARD, true);
        controller.afterStop = CARD;
        assertThrows(IllegalStateException.class, session::restore);
        controller.afterStop = PocoTmsConfig.THN31_03_BASELINE;
        session.restore();
        assertEquals(2, controller.stops);
        assertNull(journal.saved);
    }

    @Test public void trialSnapshotCannotRestoreOnAnotherControllerOrFirmware() throws Exception {
        controller.current = PocoTmsConfig.THN31_03_BASELINE;
        session.activate(CARD, true);
        controller.model = "TMS-THN31-02";
        assertThrows(IllegalStateException.class, session::restore);
        controller.model = "TMS-THN31-03";
        assertThrows(IllegalStateException.class,
                () -> new PocoTmsSession("different", journal, controller, report::add).restore());
        assertNotNull(journal.saved);
        assertEquals(0, controller.stops);
    }

    @Test public void rejectsExistingCustomProfileBeforeWriting() {
        controller.current = OTHER;
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, false));
        assertEquals(2, controller.reads);
        assertTrue(report.contains("TMS baseline · selected UID differs"));
        assertTrue(report.contains("TMS baseline repeat · 04 00 20, other 4-byte UID, UID unchanged"));
        assertFalse(String.join("\n", report).contains(OTHER.uid()));
        assertNull(journal.saved);
        assertEquals(0, controller.starts + controller.stops);
    }

    @Test public void matchingRequestedUidAndLaterIdleDoNotAuthorizeWrites() {
        controller.current = CARD;
        controller.repeat = IDLE;
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, false));
        assertEquals(2, controller.reads);
        assertTrue(report.contains("TMS baseline · selected UID matches"));
        assertTrue(report.contains("TMS baseline repeat · 04 00 20, 08 00 00 00 marker, UID changed"));
        assertNull(journal.saved);
        assertEquals(0, controller.starts + controller.stops);
    }

    @Test public void failedRepeatPreservesTheOriginalFinding() {
        controller.current = OTHER;
        controller.failRepeat = true;
        assertThrows(PocoTmsSession.UnrecognizedBaseline.class, () -> session.activate(CARD, false));
        assertEquals(2, controller.reads);
        assertTrue(report.contains("TMS baseline repeat · unavailable · Disconnected"));
        assertNull(journal.saved);
        assertEquals(0, controller.starts + controller.stops);
    }

    @Test public void activationRequiresReadbackAndDurableOriginal() {
        controller.failingRead = true;
        assertThrows(IllegalStateException.class, () -> session.activate(CARD, false));
        controller.failingRead = false;
        journal.failSave = true;
        assertThrows(IllegalStateException.class, () -> session.activate(CARD, false));
        assertEquals(0, controller.starts + controller.stops);
    }

    @Test public void activateThenRestoreAfterReopen() throws Exception {
        session.activate(CARD, false);
        assertEquals(CARD, controller.current);
        assertEquals(IDLE, journal.saved.config());
        assertThrows(IllegalStateException.class, () -> session.activate(CARD, false));
        new PocoTmsSession("firmware", journal, controller, report::add).restore();
        assertEquals(IDLE, controller.current);
        assertNull(journal.saved);
        session.restore();
        assertEquals(1, controller.stops);
    }

    @Test public void ambiguousActivationIsRestoredThroughOfficialDisable() {
        controller.rejectStart = true;
        assertThrows(IllegalStateException.class, () -> session.activate(CARD, false));
        assertEquals(1, controller.stops);
        assertNull(journal.saved);
        assertTrue(report.stream().anyMatch(s -> s.contains("Activation failed")));
        assertTrue(report.stream().anyMatch(s -> s.contains("original controller profile verified")));
    }

    @Test public void unconfirmedEnableAndFailedRestoreRemainReportableAndRetryable() throws Exception {
        controller.afterStart = IDLE;
        controller.rejectStop = true;
        Exception failure = assertThrows(IllegalStateException.class, () -> session.activate(CARD, false));
        assertTrue(failure.getMessage().contains("selected card"));
        assertEquals(1, failure.getSuppressed().length);
        assertNotNull(journal.saved);
        controller.rejectStop = false;
        session.restore();
        assertEquals(2, controller.stops);
        assertNull(journal.saved);
    }

    @Test public void stopRequiresExactOriginalReadback() throws Exception {
        session.activate(CARD, false);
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
        session.activate(CARD, false);
        PocoTmsSession updated = new PocoTmsSession("different", journal, controller, report::add);
        assertThrows(IllegalStateException.class, updated::restore);
        controller.current = OTHER;
        assertThrows(IllegalStateException.class, session::restore);
        assertEquals(0, controller.stops);
        assertNotNull(journal.saved);
    }

    @Test public void lossOfServiceDuringStopRetainsRecovery() throws Exception {
        session.activate(CARD, false);
        controller.failingRead = true;
        assertThrows(IllegalStateException.class, session::restore);
        assertNotNull(journal.saved);
        assertEquals(0, controller.stops);
    }
}
