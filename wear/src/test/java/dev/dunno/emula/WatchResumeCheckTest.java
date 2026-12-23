package dev.dunno.emula;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;
import static dev.dunno.emula.WatchResumeCheck.Status.*;
import static dev.dunno.emula.WatchNfcSession.Path.*;

public class WatchResumeCheckTest {
    private static final byte[] UID = {1, 2, 3, 4};
    private static Map<Integer, byte[]> profile() {
        Map<Integer, byte[]> fields = new HashMap<>();
        for (int id : WatchResumeCheck.parameters()) fields.put(id, new byte[] {0});
        fields.put(0x33, UID.clone());
        fields.put(0x32, new byte[] {0x20});
        return fields;
    }

    @Test public void actualReadbackDistinguishesUidChangeFromProfileChange() {
        Map<Integer, byte[]> now = profile();
        assertEquals(MATCH, WatchResumeCheck.compare(UID, profile(), now));
        now.put(0x85, new byte[]{1});
        assertEquals(PROFILE_CHANGED, WatchResumeCheck.compare(UID, profile(), now));
        now.put(0x33, new byte[]{8, 0, 0, 0});
        assertEquals(UID_CHANGED, WatchResumeCheck.compare(UID, profile(), now));
    }

    @Test public void missingPartialAndMalformedGetAreUnverified() {
        assertEquals(UNVERIFIED, WatchResumeCheck.compare(UID, null, profile()));
        assertEquals(UNVERIFIED, WatchResumeCheck.compare(UID, profile(), Map.of()));
        for (int id : WatchResumeCheck.parameters()) {
            Map<Integer, byte[]> now = profile();
            now.remove(id);
            assertEquals(UNVERIFIED, WatchResumeCheck.compare(UID, profile(), now));
            now.put(id, new byte[2]);
            assertEquals(UNVERIFIED, WatchResumeCheck.compare(UID, profile(), now));
        }
    }

    @Test public void sessionGuardProtectsTimersRawRecoveryAndFirmwareChangesInEveryRegion() {
        assertFalse(WatchResumeCheck.eligible("Samsung", "fw", null));
        for (String fw : new String[]{"fresh9ulxx", "fresh9ulzz", "unseen-region"}) {
            WatchNfcSession.Pending live = new WatchNfcSession.Pending(OEM, fw, "", "c", true);
            assertTrue(WatchResumeCheck.eligible("SAMSUNG", fw, live));
            assertFalse(WatchResumeCheck.eligible("Google", fw, live));
            assertFalse(WatchResumeCheck.eligible("Samsung", "other", live));
            assertFalse(WatchResumeCheck.eligible("Samsung", fw,
                    new WatchNfcSession.Pending(OEM, fw, "", "c", true, "tile", 5000)));
            assertFalse(WatchResumeCheck.eligible("Samsung", fw,
                    new WatchNfcSession.Pending(OEM, fw, "", "c", false)));
            for (WatchNfcSession.Path path : new WatchNfcSession.Path[]{RAW, WATCH_NFC_A}) {
                assertFalse(WatchResumeCheck.eligible("Samsung", fw,
                        new WatchNfcSession.Pending(path, fw, "saved", "c", true)));
            }
        }
    }
}
