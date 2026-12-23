package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CardCatalogTest {
    private val first = SavedCard("one", "Home", byteArrayOf(1, 2, 3, 4))
    private val second = SavedCard("two", "Office", byteArrayOf(5, 6, 7, 8))

    @Test
    fun moveShiftsCardsInBothDirectionsAndPreservesDuplicateUidRecords() {
        val copy = SavedCard("three", first.name, first.uid, 102f, 8)
        val cards = listOf(first, second, copy)
        val down = CardCatalog.move(cards, first.id, copy.id)
        assertEquals(listOf(second, copy, first), down)
        assertEquals(cards, CardCatalog.move(down, first.id, second.id))
        assertEquals(listOf(first, copy, second), CardCatalog.move(cards, copy.id, second.id))
        assertSame(first, cards.first())
    }

    @Test
    fun missingOrUnchangedDestinationsDoNotMutateTheCatalog() {
        val cards = listOf(first, second)
        assertSame(cards, CardCatalog.move(cards, first.id, first.id))
        assertSame(cards, CardCatalog.move(cards, first.id, "deleted"))
        assertSame(cards, CardCatalog.move(cards, "deleted", second.id))
    }

    @Test
    fun `appends a new card`() {
        val result = CardCatalog.upsert(listOf(first), second)

        assertEquals(listOf("one", "two"), result.map { it.id })
    }

    @Test
    fun `updates a card without changing its position`() {
        val updated = SavedCard("one", "Front door", byteArrayOf(9, 10, 11, 12))

        val result = CardCatalog.upsert(listOf(first, second), updated)

        assertEquals(listOf("one", "two"), result.map { it.id })
        assertEquals("Front door", result.first().name)
    }

    @Test
    fun `deletes only the requested card`() {
        val result = CardCatalog.delete(listOf(first, second), "one")

        assertEquals(listOf("two"), result.map { it.id })
    }
}
