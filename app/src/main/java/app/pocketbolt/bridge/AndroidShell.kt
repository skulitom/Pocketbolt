package app.pocketbolt.bridge

import app.pocketbolt.guest.Guest
import app.pocketbolt.guest.Proc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * `android <command>` from a guest shell: one command in Android's own shell, with this
 * app's permissions. Agents reach it through their own shell tool, so it is under their
 * permission mode like anything else they run. Android itself refuses an app opening
 * things, injecting touches or changing settings from there.
 */
class AndroidShell(private val guest: Guest) {
    suspend fun run(args: List<String>): Pair<Int, String> {
        val script = args.joinToString(" ")
        if (script.isBlank()) return 64 to "usage: android <command>   for example: android getprop ro.product.model"
        return withContext(Dispatchers.IO) {
            val p = Proc.start(guest.android("exec 2>&1\n$script"))
            p.stdin.close()
            coroutineScope {
                var late = false
                val limit = launch {
                    delay(LIMIT_MS)
                    late = true
                    p.stop()
                }
                val out = java.io.ByteArrayOutputStream()
                val b = ByteArray(1 shl 16)
                var more = 0L
                while (true) {
                    val n = p.stdout.read(b)
                    if (n < 0) break
                    val keep = minOf(n, MAX_BYTES - out.size())
                    out.write(b, 0, keep)
                    more += n - keep
                }
                val code = p.await()
                limit.cancel()
                val text = out.toString("UTF-8") +
                    (if (more > 0) "\n[$more more bytes are not shown]\n" else "") +
                    (if (late) "\n[stopped after ${LIMIT_MS / 60_000} minutes]\n" else "")
                (if (late) 124 else code and 0xff) to text
            }
        }
    }

    private companion object {
        const val LIMIT_MS = 5 * 60_000L
        const val MAX_BYTES = 1 shl 20
    }
}
