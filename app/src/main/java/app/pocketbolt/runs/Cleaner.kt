package app.pocketbolt.runs

/**
 * Turns raw pty output into plain lines: drops escape sequences, and applies
 * carriage returns and backspaces the way a terminal would, so a progress bar
 * ends up as its final state rather than as ten thousand characters.
 */
class Cleaner(private val onLine: (String) -> Unit) {
    private enum class S { TEXT, ESC, CSI, OSC, OSC_ESC, CHARSET }

    private var state = S.TEXT
    private val line = StringBuilder()
    private var col = 0
    private val params = StringBuilder()

    /** The line still being written. */
    val partial: String get() = line.toString()

    fun feed(chars: CharSequence) {
        for (c in chars) one(c)
    }

    fun finish() {
        if (line.isNotEmpty()) emit()
    }

    private fun one(c: Char) {
        when (state) {
            S.TEXT -> text(c)
            S.ESC -> when (c) {
                '[' -> { params.setLength(0); state = S.CSI }
                ']', 'P', '_', '^', 'X' -> state = S.OSC
                '(', ')', '*', '+', '#', '%' -> state = S.CHARSET
                else -> state = S.TEXT
            }
            S.CSI -> if (c in '@'..'~') {
                state = S.TEXT
                csi(c)
            } else if (params.length < 32) {
                params.append(c)
            }
            S.OSC -> if (c == '\u0007') state = S.TEXT else if (c == '\u001b') state = S.OSC_ESC
            S.OSC_ESC -> state = if (c == '\\') S.TEXT else S.OSC
            S.CHARSET -> state = S.TEXT
        }
    }

    private fun text(c: Char) {
        when (c) {
            '\u001b' -> state = S.ESC
            '\n' -> emit()
            '\r' -> col = 0
            '\b' -> if (col > 0) col--
            '\t' -> repeat(8 - col % 8) { put(' ') }
            else -> if (c >= ' ' && c != '\u007f') put(c)
        }
    }

    private fun csi(c: Char) {
        val n = params.toString().substringBefore(';').toIntOrNull()
        when (c) {
            'K' -> when (n ?: 0) {
                0 -> if (col < line.length) line.setLength(col)
                2 -> line.setLength(0)
            }
            'C' -> { repeat((n ?: 1).coerceIn(1, 500)) { put(if (col < line.length) line[col] else ' ') } }
            'D' -> col = (col - (n ?: 1)).coerceAtLeast(0)
            'G' -> col = ((n ?: 1) - 1).coerceIn(0, 500)
        }
    }

    private fun put(c: Char) {
        // A runaway line without newlines must not grow without bound.
        if (col >= MAX) emit()
        while (line.length < col) line.append(' ')
        if (col < line.length) line.setCharAt(col, c) else line.append(c)
        col++
    }

    private fun emit() {
        onLine(line.toString().trimEnd())
        line.setLength(0)
        col = 0
    }

    private companion object {
        const val MAX = 4000
    }
}
