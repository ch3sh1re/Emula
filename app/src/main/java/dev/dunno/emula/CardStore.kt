package dev.dunno.emula

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object CardStore {
    private const val FILE_NAME = "office_cards"
    private const val KEY_CARDS = "cards"

    @JvmStatic
    @Synchronized
    fun getCards(context: Context): List<SavedCard> {
        val serialized = preferences(context).getString(KEY_CARDS, "[]") ?: "[]"
        return try {
            val array = JSONArray(serialized)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    val uid = Base64.decode(item.getString("uid"), Base64.NO_WRAP)
                    if (!UidCodec.isSupportedLength(uid.size)) continue
                    // Only a new explicit selection is active. Never fall back to the old byte.
                    val manual = (item.opt("manualSak") as? Int)?.takeIf(CardSak::isByte)
                    val hue = item.optDouble("colorHue").toFloat().takeIf(CardPalette::valid)
                    add(
                        SavedCard(
                            id = item.getString("id"),
                            name = item.optString(
                                "name",
                                context.getString(R.string.default_card_name),
                            ),
                            uid = uid,
                            colorHue = hue ?: CardPalette.defaultHue(size),
                            manualColor = hue != null && item.optBoolean("manualColor", false),
                            sak = manual,
                            archivedSak = if (manual == null) (item.opt("sak") as? Int)?.takeIf(CardSak::isByte) else null,
                        ),
                    )
                }
            }
        } catch (error: Exception) {
            AppLog.warning("Could not read saved cards", error)
            emptyList()
        }
    }

    @JvmStatic
    @Synchronized
    @JvmOverloads
    fun save(
        context: Context,
        existing: SavedCard?,
        name: String?,
        uid: ByteArray,
        sak: Int? = existing?.takeIf { it.hasSameUid(uid) }?.sak,
        colorHue: Float? = null,
    ): SavedCard {
        val normalizedName = name
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: context.getString(R.string.default_card_name)
        val cards = getCards(context)
        val stored = cards.firstOrNull { it.id == existing?.id }
        val hue = colorHue ?: stored?.colorHue
            ?: unusedHue(cards.size, cards.mapNotNullTo(mutableSetOf()) { it.colorHue })
        val saved = SavedCard(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = normalizedName,
            uid = uid,
            colorHue = hue,
            manualColor = colorHue != null || stored?.manualColor == true,
            sak = sak,
            archivedSak = existing?.takeIf { sak == null && it.hasSameUid(uid) }?.archivedSak,
        )
        writeCards(context, CardCatalog.upsert(cards, saved))
        return saved
    }

    @JvmStatic
    @Synchronized
    fun delete(context: Context, id: String) {
        writeCards(context, CardCatalog.delete(getCards(context), id))
    }

    @JvmStatic
    @Synchronized
    fun move(context: Context, id: String, targetId: String) {
        // A watch transfer or edit may have changed the catalog since the gesture began.
        val cards = getCards(context)
        val reordered = CardCatalog.move(cards, id, targetId)
        if (reordered !== cards) writeCards(context, reordered)
    }

    @JvmStatic
    @Synchronized
    fun replaceAll(context: Context, cards: List<SavedCard>) {
        writeCards(context, cards)
    }

    @JvmStatic
    @Synchronized
    fun appendReceived(context: Context, incoming: List<WatchCardPacket.Entry>): WatchCardPacket.Result {
        val merge = WatchCardPacket.append(
            getCards(context), incoming, context.getString(R.string.default_card_name),
        )
        if (merge.result.added > 0) writeCards(context, merge.cards)
        return merge.result
    }

    @JvmStatic
    @Synchronized
    fun applyReceivedColors(context: Context, incoming: List<WatchCardPacket.Entry>, hues: FloatArray) {
        val colors = mutableMapOf<String, Float>()
        incoming.forEachIndexed { index, entry -> colors.putIfAbsent(Hex.bytes(entry.uid), hues[index]) }
        val cards = getCards(context)
        val updated = cards.map { card ->
            val hue = colors[Hex.bytes(card.uid)]
            if (card.manualColor || hue == null || hue == card.colorHue) card
            else SavedCard(card.id, card.name, card.uid, hue, card.sak, card.archivedSak)
        }
        if (updated != cards) writeCards(context, updated)
    }

    @JvmStatic
    fun nextColorHue(context: Context): Float {
        val cards = getCards(context)
        return unusedHue(cards.size, cards.mapNotNullTo(mutableSetOf()) { it.colorHue })
    }

    private fun unusedHue(index: Int, used: Set<Float>): Float =
        generateSequence(index) { it + 1 }.map(CardPalette::defaultHue).first { it !in used }

    private fun writeCards(context: Context, cards: List<SavedCard>) {
        try {
            val array = JSONArray()
            val used = cards.mapNotNullTo(mutableSetOf()) { it.colorHue }
            cards.forEachIndexed { index, card ->
                val hue = card.colorHue ?: unusedHue(index, used).also { used.add(it) }
                array.put(
                    JSONObject()
                        .put("id", card.id)
                        .put("name", card.name)
                        .put("colorHue", hue.toDouble())
                        .apply { if (card.manualColor) put("manualColor", true) }
                        .putOpt("sak", card.archivedSak)
                        .putOpt("manualSak", card.sak)
                        .put("uid", Base64.encodeToString(card.uid, Base64.NO_WRAP)),
                )
            }
            check(
                preferences(context)
                    .edit()
                    .putString(KEY_CARDS, array.toString())
                    .commit(),
            ) { "SharedPreferences commit failed" }
        } catch (error: Exception) {
            throw IllegalStateException("Could not save cards", error)
        }
    }

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
}
