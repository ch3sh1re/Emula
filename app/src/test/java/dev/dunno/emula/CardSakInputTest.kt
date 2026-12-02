package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardSakInputTest {
    @Test
    fun allBytesRoundTripAsTwoHexDigits() {
        for (byte in 0..255) {
            val text = CardSak.hex(byte)
            assertEquals(2, text.length)
            assertEquals(byte, CardSak.parse(text))
            assertEquals(byte, CardSak.parse(text.lowercase()))
        }
        for (invalid in listOf("", "F", "F00", "0x00", "0XFF", " 00", "00 ", "G0", "ＦＦ")) {
            assertNull(CardSak.parse(invalid))
        }
    }

    @Test
    fun typingDeletionAndReplacementRespectTheSelection() {
        assertNull(CardSak.filterEdit("f", 0, 1, "", 0, 0))
        assertNull(CardSak.filterEdit("f", 0, 1, "F", 1, 1))
        assertNull(CardSak.filterEdit("", 0, 0, "FF", 0, 2))
        assertNull(CardSak.filterEdit(" 2a ", 1, 3, "FF", 0, 2))
        assertNull(CardSak.filterEdit("b", 0, 1, "FF", 0, 1))
    }

    @Test
    fun invalidPasteKeepsTheWholeSelectedText() {
        assertEquals("", CardSak.filterEdit("0x00", 0, 4, "", 0, 0))
        assertEquals("2A", CardSak.filterEdit("0x00", 0, 4, "2A", 0, 2))
        assertEquals("A", CardSak.filterEdit("12", 0, 2, "2A", 1, 2))
        assertEquals("2A", CardSak.filterEdit("G0", 0, 2, "2A", 0, 2))
        assertEquals("", CardSak.filterEdit("1", 0, 1, "2A", 2, 2))
    }
}
