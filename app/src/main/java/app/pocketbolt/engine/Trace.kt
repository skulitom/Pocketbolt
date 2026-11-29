package app.pocketbolt.engine

import java.io.File

/**
 * The last things an agent's process and Pocketbolt said to each other, so that "Working" can be
 * looked into. In memory only: it goes when the chat's process does, and nothing is sent anywhere.
 */
class Trace {
    data class Line(val at: Long, val kind: Kind, val text: String)

    enum class Kind { IN, OUT, ERR, NOTE }

    private val lines = ArrayDeque<Line>()

    /** When the agent last said anything at all. */
    @Volatile
    var heard = System.currentTimeMillis()
        private set

    fun add(kind: Kind, text: String) {
        val t = System.currentTimeMillis()
        if (kind == Kind.IN) heard = t
        synchronized(lines) {
            val last = lines.lastOrNull()
            // Streams arrive a word at a time: one line that counts them says as much as two hundred.
            val key = streamKey(text)
            if (key != null && last != null && last.kind == kind && last.text.startsWith(key)) {
                val n = last.text.substringAfterLast(" ×", "1").toIntOrNull() ?: 1
                lines[lines.lastIndex] = Line(t, kind, "$key ×${n + 1}")
            } else {
                lines.addLast(Line(t, kind, key ?: text.take(MAX)))
                while (lines.size > KEEP) lines.removeFirst()
            }
        }
    }

    fun all(): List<Line> = synchronized(lines) { lines.toList() }

    companion object {
        private const val KEEP = 250
        private const val MAX = 360
        private val STREAM = Regex("agent_message_chunk|agent_thought_chunk|text_delta|thinking_delta|input_json_delta|signature_delta|agentMessage/delta|summaryTextDelta|outputDelta")

        /** A streaming message in one word, or null if it is not one. */
        internal fun streamKey(text: String): String? = STREAM.find(text)?.value
    }
}

/** What this app is running right now, as the kernel sees it. Only this app's own processes are visible to it. */
data class Process(val pid: Int, val state: Char, val cpu: Long, val command: String) {
    companion object {
        fun all(): List<Process> = File("/proc").list().orEmpty().mapNotNull { it.toIntOrNull() }.mapNotNull { pid ->
            try {
                val cmd = File("/proc/$pid/cmdline").readText().split('\u0000').filter { it.isNotEmpty() }
                if (cmd.isEmpty() || pid == android.os.Process.myPid()) return@mapNotNull null
                val stat = File("/proc/$pid/stat").readText().substringAfterLast(") ").split(' ')
                val name = cmd[0].substringAfterLast('/')
                // proot is how everything runs here; what it runs is listed too.
                if (name.startsWith("libproot")) return@mapNotNull null
                Process(pid, stat[0][0], stat[11].toLong() + stat[12].toLong(), (listOf(name) + cmd.drop(1)).joinToString(" ").take(200))
            } catch (_: Exception) {
                null
            }
        }
    }
}
