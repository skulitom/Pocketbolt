package app.pocketbolt.ui

/**
 * What a person is about to approve has to read as what will run. Characters that show
 * as nothing, or that reorder the text around them, are spelled out.
 */
fun visible(s: String): String {
    val b = StringBuilder(s.length)
    var prev = 0
    s.codePoints().forEach { c ->
        // Emoji are built from several code points, joined by invisible ones.
        val emoji = (c == 0x200D || c == 0xFE0E || c == 0xFE0F) && prev >= 0x2190
        if (!emoji && unseen(c)) b.append("\u27E8U+").append(c.toString(16).uppercase().padStart(4, '0')).append('\u27E9')
        else b.appendCodePoint(c)
        prev = c
    }
    return b.toString()
}

private fun unseen(c: Int): Boolean = when (c) {
    '\n'.code, '\t'.code, ' '.code -> false
    // Letters and symbols that draw nothing, and variation selectors.
    0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x2800, 0x3164, 0xFFA0, in 0xFE00..0xFE0F, in 0xE0100..0xE01EF -> true
    else -> when (Character.getType(c).toByte()) {
        Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
        Character.SPACE_SEPARATOR, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
        -> true
        else -> false
    }
}
