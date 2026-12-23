package dev.dunno.emula

/** Pure list operations shared by persistence code and unit tests. */
internal object CardCatalog {
    @JvmStatic
    fun upsert(cards: List<SavedCard>, saved: SavedCard): List<SavedCard> {
        val result = cards.toMutableList()
        val existingIndex = result.indexOfFirst { it.id == saved.id }
        if (existingIndex >= 0) {
            result[existingIndex] = saved
        } else {
            result += saved
        }
        return result
    }

    @JvmStatic
    fun delete(cards: List<SavedCard>, id: String): List<SavedCard> =
        cards.filterNot { it.id == id }

    /** Place the dragged record at the target's slot, shifting intervening cards by one. */
    fun move(cards: List<SavedCard>, id: String, targetId: String): List<SavedCard> {
        val from = cards.indexOfFirst { it.id == id }
        val to = cards.indexOfFirst { it.id == targetId }
        if (from < 0 || to < 0 || from == to) return cards
        return cards.toMutableList().apply { add(to, removeAt(from)) }
    }
}
