package dev.dunno.emula

internal class SavedCard @JvmOverloads constructor(
    @JvmField val id: String,
    @JvmField val name: String,
    uid: ByteArray,
    @JvmField val colorHue: Float? = null,
    @JvmField val sak: Int? = null,
) {
    @JvmField
    val uid: ByteArray = uid.copyOf()

    init {
        require(UidCodec.isSupportedLength(uid.size)) {
            "UID must contain 4, 7, or 10 bytes"
        }
        require(colorHue == null || CardPalette.valid(colorHue)) { "Color hue must be in [0, 360)" }
        require(CardSak.accepts(uid, sak)) { "Unsupported SAK for this UID" }
    }

    fun hasSameUid(other: ByteArray?): Boolean = other != null && uid.contentEquals(other)

    fun hueOrDefault(index: Int): Float = colorHue ?: CardPalette.defaultHue(index)
}

internal object CardSak {
    private val sampleUid = byteArrayOf(0x53, 0x41, 0x4B, 0x21)
    private val bytePattern = Regex("[0-9A-Fa-f]{2}")

    @JvmStatic fun testUid(): ByteArray = sampleUid.copyOf()
    @JvmStatic fun accepts(uid: ByteArray, sak: Int?): Boolean =
        sak == null || sak == 0x00 || sak == 0x20 || (sak in 0..255 && uid.contentEquals(sampleUid))

    @JvmStatic fun parse(text: String): Int? =
        text.takeIf { it.matches(bytePattern) }?.toInt(16)

    @JvmStatic fun hex(sak: Int): String = "%02X".format(java.util.Locale.ROOT, sak)
}
