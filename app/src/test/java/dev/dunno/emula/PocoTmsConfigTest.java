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

    @Test public void readsTestUidButDoesNotAdmitItAsAnIdleBaseline() {
        assertEquals(PocoTmsConfig.TEST, read("400311 0004 300104 310100 320120 3304454D554C"));
        assertFalse(PocoTmsConfig.TEST.isStockIdle());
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
}
