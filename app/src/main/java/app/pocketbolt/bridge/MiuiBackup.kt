package app.pocketbolt.bridge

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * The files Xiaomi's own "Back up and restore" writes to /sdcard/MIUI/backup: a few lines of
 * Xiaomi's, then an ordinary Android backup (a few lines, then a tar, maybe deflated). One file
 * inside can be read, or replaced in a copy; everything else is passed through byte for byte.
 * It is the person who makes the backup, and who restores it.
 */
internal object MiuiBackup {
    class Entry(val name: String, val size: Long, val type: Char)

    private const val MAGIC = "ANDROID BACKUP"
    private const val BLOCK = 512

    private class Head(val lines: List<String>, val packed: Boolean)

    /** Leaves [i] at the first byte of the archive. */
    private fun head(i: InputStream): Head {
        val lines = ArrayList<String>()
        while (MAGIC !in lines) {
            if (lines.size > 8) throw IOException("This is not a backup file of Xiaomi's or Android's.")
            lines += line(i)
        }
        // Version, whether it is deflated, how it is encrypted.
        repeat(3) { lines += line(i) }
        if (lines.last() != "none") throw IOException("This backup is encrypted. Make one without a password.")
        return Head(lines, lines[lines.size - 2] == "1")
    }

    private fun line(i: InputStream): String {
        val b = java.io.ByteArrayOutputStream()
        while (true) {
            val c = i.read()
            if (c < 0 || b.size() > 500) throw IOException("This is not a backup file of Xiaomi's or Android's.")
            if (c == '\n'.code) return b.toString("UTF-8")
            b.write(c)
        }
    }

    fun list(f: File): List<Entry> {
        val out = ArrayList<Entry>()
        walk(f) { e, _, _ -> out += e }
        return out
    }

    /** False if there is no such file in it. */
    fun get(f: File, name: String, to: File): Boolean {
        var found = false
        walk(f) { e, data, _ ->
            if (e.name == name && e.type == '0') {
                found = true
                to.outputStream().use { data.copyTo(it) }
            }
        }
        return found
    }

    /** Writes [to], a copy of [f] in which the file [name] has the contents of [with]. */
    fun put(f: File, name: String, with: File, to: File): Boolean {
        var found = false
        var ok = false
        try {
            f.inputStream().buffered(1 shl 16).use { raw ->
                val h = head(raw)
                to.outputStream().buffered(1 shl 16).use { plain ->
                    plain.write((h.lines.joinToString("\n") + "\n").toByteArray())
                    val out: OutputStream = if (h.packed) DeflaterOutputStream(plain) else plain
                    tar(if (h.packed) InflaterInputStream(raw) else raw, out) { e, data, header ->
                        if (e.name == name && e.type == '0') {
                            found = true
                            resize(header, with.length())
                            out.write(header)
                            with.inputStream().use { it.copyTo(out) }
                            out.write(ByteArray(pad(with.length())))
                        } else {
                            out.write(header)
                            data.copyTo(out)
                            out.write(ByteArray(pad(e.size)))
                        }
                    }
                    if (out is DeflaterOutputStream) out.finish()
                }
            }
            ok = found
        } finally {
            if (!ok) to.delete()
        }
        return found
    }

    private fun walk(f: File, each: (Entry, InputStream, ByteArray) -> Unit) = f.inputStream().buffered(1 shl 16).use { raw ->
        val h = head(raw)
        tar(if (h.packed) InflaterInputStream(raw) else raw, null, each)
    }

    /** [tail]: where what follows the last file goes, the zeros that end an archive. */
    private fun tar(s: InputStream, tail: OutputStream?, each: (Entry, InputStream, ByteArray) -> Unit) {
        val d = DataInputStream(s)
        // Names that do not fit a header come in a file of their own before it.
        var long: String? = null
        while (true) {
            val b = ByteArray(BLOCK)
            try {
                d.readFully(b)
            } catch (_: EOFException) {
                return
            }
            if (b.all { it == 0.toByte() }) {
                tail?.write(b)
                tail?.let { s.copyTo(it) }
                return
            }
            if (sum(b) != octal(b, 148, 8)) throw IOException("The archive is damaged.")
            val size = octal(b, 124, 12)
            val type = b[156].toInt().toChar().let { if (it == '\u0000') '0' else it }
            val limited = Limited(d, size)
            if (type == 'x' || type == 'L') {
                if (size > 1 shl 16) throw IOException("The archive is damaged.")
                val note = ByteArray(size.toInt()).also { limited.readFully(it) }
                if (type == 'L') long = String(note).trimEnd('\u0000') else {
                    Regex("(?:^|\n)\\d+ path=([^\n]*)\n").find(String(note))?.let { long = it.groupValues[1] }
                    if (Regex("(?:^|\n)\\d+ size=").containsMatchIn(String(note))) throw IOException("There is a file in it that is too big for this.")
                }
                each(Entry("", size, type), note.inputStream(), b)
            } else {
                each(Entry(long ?: name(b), size, type), limited, b)
                long = null
            }
            limited.skipRest()
            d.readFully(ByteArray(pad(size)))
        }
    }

    private class Limited(private val s: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else s.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = s.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }

        fun readFully(b: ByteArray) = DataInputStream(this).readFully(b)

        fun skipRest() {
            val b = ByteArray(1 shl 16)
            while (left > 0) if (read(b, 0, b.size) < 0) throw EOFException("The archive ends too early.")
        }
    }

    private fun pad(size: Long) = ((BLOCK - size % BLOCK) % BLOCK).toInt()
    private fun text(b: ByteArray, at: Int, n: Int) = String(b, at, n).substringBefore('\u0000')
    private fun name(b: ByteArray): String {
        val prefix = if (text(b, 257, 5) == "ustar") text(b, 345, 155) else ""
        return if (prefix.isEmpty()) text(b, 0, 100) else prefix + "/" + text(b, 0, 100)
    }

    private fun octal(b: ByteArray, at: Int, n: Int): Long = text(b, at, n).trim().ifEmpty { "0" }.toLongOrNull(8) ?: throw IOException("The archive is damaged.")

    private fun sum(b: ByteArray): Long = b.indices.sumOf { if (it in 148 until 156) 32L else (b[it].toLong() and 0xff) }

    private fun resize(b: ByteArray, size: Long) {
        ("%011o".format(java.util.Locale.ROOT, size) + "\u0000").toByteArray().copyInto(b, 124)
        ("%06o".format(java.util.Locale.ROOT, sum(b)) + "\u0000 ").toByteArray().copyInto(b, 148)
    }

    const val USAGE = "usage: phone miui-backup list <file.bak> | get <file.bak> <name inside> <to> | put <file.bak> <name inside> <from> <new file.bak>"

    /** `phone miui-backup ...`, with paths turned into files by [file]. */
    fun run(args: List<String>, file: (String) -> File): Pair<Int, String> = try {
        val f = args.getOrNull(1)?.let(file)
        when {
            f == null || !f.isFile -> 1 to if (f == null) USAGE else "No such file: ${args[1]}"
            args[0] == "list" && args.size == 2 -> 0 to list(f).filter { it.type != 'x' && it.type != 'L' }.joinToString("\n") { "${it.size}\t${it.name}" }
            args[0] == "get" && args.size == 4 -> if (get(f, args[2], file(args[3]))) 0 to "Written to ${args[3]}." else 1 to "There is no ${args[2]} in it."
            args[0] == "put" && args.size == 5 -> {
                val to = file(args[4])
                if (to.exists()) 1 to "${args[4]} exists. Write to a new file: the old backup is what to go back to."
                else if (!file(args[3]).isFile) 1 to "No such file: ${args[3]}"
                else if (put(f, args[2], file(args[3]), to)) 0 to "Written to ${args[4]}, ${to.length()} bytes (was ${f.length()})." else 1 to "There is no ${args[2]} in it."
            }
            else -> 64 to USAGE
        }
    } catch (e: IOException) {
        1 to (e.message ?: "It cannot be read.")
    }
}
