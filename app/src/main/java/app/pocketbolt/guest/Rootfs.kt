package app.pocketbolt.guest

import android.system.Os
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Downloads, verifies and unpacks the Ubuntu base image. */
class Rootfs(private val guest: Guest, private val cache: File) {
    companion object {
        const val VERSION = "24.04.5"
        private val arm = android.os.Build.SUPPORTED_ABIS.firstOrNull() != "x86_64"
        private val ARCH = if (arm) "arm64" else "amd64" // amd64 is for the emulator
        private val SHA256 = if (arm) "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2" else "e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86"
        private val SOURCE =
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-$VERSION-base-$ARCH.tar.gz"
    }

    /** Blocking. progress: 0..1 within a named step. */
    fun install(progress: (step: String, fraction: Float) -> Unit) {
        val file = File(cache, "ubuntu-base-$VERSION-$ARCH.tar.gz")
        if (!file.exists() || sha256(file) != SHA256) download(file) { progress("Downloading Ubuntu", it) }
        progress("Checking download", 1f)
        val got = sha256(file)
        if (got != SHA256) {
            file.delete()
            throw IOException("The Ubuntu download does not match its checksum ($got). Try again.")
        }
        guest.markRemoved()
        guest.rootfs.deleteRecursively()
        guest.rootfs.mkdirs()
        val total = file.length().toFloat()
        var read = 0L
        val counted = object : InputStream() {
            val inner = file.inputStream()
            override fun read(): Int = inner.read().also { if (it >= 0) read++ }
            override fun read(b: ByteArray, o: Int, l: Int): Int = inner.read(b, o, l).also { if (it > 0) read += it }
            override fun close() = inner.close()
        }
        GZIPInputStream(BufferedInputStream(counted, 1 shl 16), 1 shl 16).use { gz ->
            Tar.extract(gz, guest.rootfs) { progress("Unpacking Ubuntu", read / total) }
        }
        guest.configure()
        guest.markInstalled(VERSION)
        file.delete()
    }

    private fun download(to: File, progress: (Float) -> Unit) {
        val part = File(to.path + ".part")
        val c = URL(SOURCE).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        try {
            if (c.responseCode != 200) throw IOException("cdimage.ubuntu.com answered ${c.responseCode}")
            val total = c.contentLengthLong.toFloat()
            var n = 0L
            c.inputStream.use { i ->
                part.outputStream().use { o ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        val r = i.read(b)
                        if (r < 0) break
                        o.write(b, 0, r)
                        n += r
                        if (total > 0) progress(n / total)
                    }
                }
            }
            if (!part.renameTo(to)) throw IOException("could not save the download")
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(1 shl 16)
            while (true) {
                val r = i.read(b)
                if (r < 0) break
                d.update(b, 0, r)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Just enough tar: ustar, GNU long names, pax paths. No devices, no ownership. */
internal object Tar {
    /** How extraction touches the filesystem; swapped out in tests, where android.system.Os does not exist. */
    interface Fs {
        fun symlink(target: String, at: File)
        fun chmod(f: File, mode: Int)
    }

    private object Android : Fs {
        override fun symlink(target: String, at: File) = Os.symlink(target, at.path)
        override fun chmod(f: File, mode: Int) = Os.chmod(f.path, mode)
    }

    fun extract(input: InputStream, dest: File, fs: Fs = Android, tick: () -> Unit = {}) {
        val header = ByteArray(512)
        var longName: String? = null
        var longLink: String? = null
        var pax: Map<String, String> = emptyMap()
        val hard = mutableListOf<Triple<File, String, Int>>()
        while (readFully(input, header)) {
            if (header.all { it.toInt() == 0 }) break
            val type = header[156].toInt().toChar()
            val size = pax["size"]?.toLong() ?: number(header, 124, 12)
            when (type) {
                'L' -> { longName = text(input, size); continue }
                'K' -> { longLink = text(input, size); continue }
                'x' -> { pax = parsePax(text(input, size, strip = false)); continue }
                'g' -> { text(input, size); continue }
            }
            val prefix = str(header, 345, 155)
            val plain = str(header, 0, 100).let { if (prefix.isEmpty()) it else "$prefix/$it" }
            val name = pax["path"] ?: longName ?: plain
            val link = pax["linkpath"] ?: longLink ?: str(header, 157, 100)
            val mode = number(header, 100, 8).toInt() and 0x1ff
            longName = null
            longLink = null
            pax = emptyMap()

            val out = resolve(dest, name)
            when (type) {
                '5' -> {
                    out.mkdirs()
                    fs.chmod(out, mode or 0x1c0) // keep u+rwx, or nothing can be created inside
                }
                '2' -> {
                    out.parentFile?.mkdirs()
                    out.delete()
                    fs.symlink(link, out)
                }
                // Apps may not create hard links. Copied at the end, when every target exists.
                '1' -> hard += Triple(out, link, mode)
                '0', '\u0000' -> {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { copy(input, it, size) }
                    skip(input, pad(size))
                    fs.chmod(out, mode or 0x180)
                    tick()
                }
                else -> { skip(input, size + pad(size)) } // devices, fifos
            }
        }
        for ((out, link, mode) in hard) {
            out.parentFile?.mkdirs()
            resolve(dest, link).copyTo(out, overwrite = true)
            fs.chmod(out, mode or 0x180)
        }
    }

    private fun resolve(dest: File, name: String): File {
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (".." in parts) throw IOException("unsafe path in archive: $name")
        return if (parts.isEmpty()) dest else File(dest, parts.joinToString("/"))
    }

    private fun pad(size: Long) = (512 - size % 512) % 512

    private fun text(i: InputStream, size: Long, strip: Boolean = true): String {
        if (size > 1 shl 20) throw IOException("oversized archive header")
        val b = ByteArray(size.toInt())
        if (!readFully(i, b)) throw IOException("archive ends early")
        skip(i, pad(size))
        return String(b, Charsets.UTF_8).let { if (strip) it.trimEnd('\u0000') else it }
    }

    private fun parsePax(s: String): Map<String, String> {
        // "<length> <key>=<value>\n", where length counts bytes of the whole record.
        val b = s.toByteArray(Charsets.UTF_8)
        val out = HashMap<String, String>()
        var i = 0
        while (i < b.size) {
            var sp = i
            while (sp < b.size && b[sp] != ' '.code.toByte()) sp++
            val len = String(b, i, sp - i).toIntOrNull() ?: break
            if (len <= 0 || i + len > b.size) break
            val rec = String(b, sp + 1, i + len - sp - 2, Charsets.UTF_8)
            val eq = rec.indexOf('=')
            if (eq > 0) out[rec.substring(0, eq)] = rec.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun number(h: ByteArray, at: Int, len: Int): Long {
        if (h[at].toInt() and 0x80 != 0) { // GNU base-256
            var v = (h[at].toLong() and 0x7f)
            for (i in at + 1 until at + len) v = (v shl 8) or (h[i].toLong() and 0xff)
            return v
        }
        return str(h, at, len).trim().ifEmpty { "0" }.toLong(8)
    }

    private fun str(h: ByteArray, at: Int, len: Int): String {
        var end = at
        while (end < at + len && h[end].toInt() != 0) end++
        return String(h, at, end - at, Charsets.UTF_8)
    }

    private fun readFully(i: InputStream, b: ByteArray): Boolean {
        var n = 0
        while (n < b.size) {
            val r = i.read(b, n, b.size - n)
            if (r < 0) return false
            n += r
        }
        return true
    }

    private fun copy(i: InputStream, o: java.io.OutputStream, size: Long) {
        val b = ByteArray(1 shl 16)
        var left = size
        while (left > 0) {
            val r = i.read(b, 0, minOf(b.size.toLong(), left).toInt())
            if (r < 0) throw IOException("archive ends early")
            o.write(b, 0, r)
            left -= r
        }
    }

    private fun skip(i: InputStream, n: Long) {
        val b = ByteArray(8192)
        var left = n
        while (left > 0) {
            val r = i.read(b, 0, minOf(b.size.toLong(), left).toInt())
            if (r < 0) return
            left -= r
        }
    }
}
