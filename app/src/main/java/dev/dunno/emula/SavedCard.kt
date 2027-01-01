package dev.dunno.emula

internal class SavedCard @JvmOverloads constructor(
    @JvmField val id: String,
    @JvmField val name: String,
    uid: ByteArray,
    @JvmField val colorHue: Float? = null,
    @JvmField val sak: Int? = null,
    // Older backups could contain a SAK even when the phone always used Auto.
    @JvmField val archivedSak: Int? = null,
    // A watch edit takes precedence over subsequent colors received for this UID.
    @JvmField val manualColor: Boolean = false,
) {
    @JvmField
    val uid: ByteArray = uid.copyOf()

    init {
        require(UidCodec.isSupportedLength(uid.size)) {
            "UID must contain 4, 7, or 10 bytes"
        }
        require(colorHue == null || CardPalette.valid(colorHue)) { "Invalid card color" }
        require(!manualColor || colorHue != null)
        require(sak == null || CardSak.isByte(sak)) { "SAK must fit in one byte" }
        require(archivedSak == null || (sak == null && CardSak.isByte(archivedSak)))
    }

    fun hasSameUid(other: ByteArray?): Boolean = other != null && uid.contentEquals(other)

    fun hueOrDefault(index: Int): Float = colorHue ?: CardPalette.defaultHue(index)
}

internal object CardSak {
    private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'A'..'F' || c in 'a'..'f'

    fun isByte(value: Int): Boolean = value in 0..0xFF

    @JvmStatic fun parse(text: String): Int? =
        text.takeIf { it.length == 2 && it.all(::isHexDigit) }?.toInt(16)

    @JvmStatic fun hex(sak: Int): String = "%02X".format(java.util.Locale.ROOT, sak)
}
