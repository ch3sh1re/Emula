package dev.dunno.emula;

import static org.junit.Assert.*;

import org.junit.Test;

public class PocoTmsConfigTest {
    private static PocoTmsConfig read(String hex) {
        return PocoTmsConfig.readResponse(PocoTmsConfig.HEX.parseHex(hex.replace(" ", "")));
    }

    @Test public void readsIdleInBothDefaultRepresentations() {
        assertEquals(PocoTmsConfig.idle("08000000"), read("400311 0004 330408000000 320120 300104 310100"));
        assertEquals(PocoTmsConfig.idle(""), read("40030D 0004 300104 310100 320120 3300"));
    }

    @Test public void readsSelectedUidButDoesNotAdmitItAsAnIdleBaseline() {
        PocoTmsConfig card = PocoTmsConfig.forCard(new byte[] {1, 2, 3, 4});
        assertEquals(card, read("400311 0004 300104 310100 320120 330401020304"));
        assertFalse(card.isStockIdle());
        assertThrows(IllegalArgumentException.class, () -> PocoTmsConfig.forCard(new byte[] {8, 0, 0, 0}));
        assertThrows(IllegalArgumentException.class, () -> PocoTmsConfig.forCard(new byte[5]));
        assertFalse(new PocoTmsConfig(6,0,0x20,"08000000").isStockIdle());
        assertFalse(new PocoTmsConfig(4,0,0,"").isStockIdle());
        assertThrows(IllegalStateException.class, () -> PocoTmsConfig.idle(null));
    }

    @Test public void rejectsWrongHeaderMalformedLengthsDuplicatesAndTrailingData() {
        String[] invalid = {
                "600311 0004 300104 310100 320120 330408000000",
                "400211 0004 300104 310100 320120 330408000000",
                "400312 0004 300104 310100 320120 330408000000",
                "400311 0904 300104 310100 320120 330408000000",
                "400311 0003 300104 310100 320120 330408000000",
                "400311 0004 300104 300100 320120 330408000000",
                "400311 0004 300104 310100 320120 340408000000",
                "400312 0004 300104 310100 320120 330408000000 00",
                "40030F 0004 300104 310100 320120 33020800",
                "40030D 0004 300104 310100 320120 3304"};
        for (String frame : invalid) assertThrows(frame, IllegalStateException.class, () -> read(frame));
        assertThrows(IllegalStateException.class, () -> PocoTmsConfig.readResponse(null));
    }

    @Test public void otherCardUidIsNotExportedInReport() {
        PocoTmsConfig foreign = read("400314 0004 300104 310100 320120 3307DEADBEEF123456");
        assertFalse(foreign.isStockIdle());
        assertFalse(foreign.describe().contains("DEADBEEF"));
    }

    @Test public void reportsUidShapesWithoutTreatingThemAsProofOfIdle() {
        assertTrue(PocoTmsConfig.idle("").describe().contains("empty UID"));
        assertTrue(PocoTmsConfig.idle("08000000").describe().contains("08 00 00 00 marker"));
        String[] unknown = {"00000000", "08AABBCC", "AABBCCDD", "08AABBCCDDEEFF"};
        String[] descriptions = {"four zero bytes", "4-byte UID with 08 prefix", "other 4-byte UID", "other 7-byte UID"};
        for (int i = 0; i < unknown.length; i++) {
            PocoTmsConfig config = new PocoTmsConfig(4, 0, 0x20, unknown[i]);
            assertFalse(config.isStockIdle());
            assertEquals("04 00 20, " + descriptions[i], config.describe());
        }
    }
}
