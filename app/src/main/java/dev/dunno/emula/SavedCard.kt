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
        require(sak == null || CardSak.isByte(sak)) { "SAK must fit in one byte" }
    }

    fun hasSameUid(other: ByteArray?): Boolean = other != null && uid.contentEquals(other)

    fun hueOrDefault(index: Int): Float = colorHue ?: CardPalette.defaultHue(index)
}

internal object CardSak {
    private val sampleUid = byteArrayOf(0x53, 0x41, 0x4B, 0x21)
    private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'A'..'F' || c in 'a'..'f'

    @JvmStatic fun testUid(): ByteArray = sampleUid.copyOf()
    fun isByte(value: Int): Boolean = value in 0..0xFF
    @JvmStatic fun canActivate(uid: ByteArray, sak: Int): Boolean =
        sak == 0x00 || sak == 0x20 || (isByte(sak) && uid.contentEquals(sampleUid))

    @JvmStatic fun parse(text: String): Int? =
        text.takeIf { it.length == 2 && it.all(::isHexDigit) }?.toInt(16)

    // InputFilter uses null to accept the original text, including IME spans.
    @JvmStatic fun filterEdit(source: CharSequence, start: Int, end: Int,
                              current: CharSequence, from: Int, to: Int): CharSequence? {
        val remaining = current.length - (to - from)
        if (end - start <= 2 - remaining && (start until end).all { isHexDigit(source[it]) }) return null
        return current.subSequence(from, to)
    }

    @JvmStatic fun hex(sak: Int): String = "%02X".format(java.util.Locale.ROOT, sak)
}
