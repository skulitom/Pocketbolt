package app.pocketbolt.runs

import app.pocketbolt.guest.Cmd
import app.pocketbolt.guest.Guest
import app.pocketbolt.guest.Proc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStreamReader

/** Where a command runs. A new one (say, adb-level via Shizuku) is a new entry here and a branch in [Runs.resolve]. */
@Serializable
enum class Target { LINUX, ANDROID }

@Serializable
enum class RunState { PROPOSED, RUNNING, EXITED, STOPPED, DISMISSED, LOST }

/**
 * One command: proposed by an agent or typed by the person, run only by the
 * person's tap, its output kept where both of them can read it.
 */
@Serializable
data class Run(
    val id: String,
    val target: Target,
    val command: String,
    val cwd: String,
    val why: String = "",
    /** The chat it belongs to; empty when typed on the Commands screen. */
    val session: String = "",
    val byAgent: Boolean = false,
    val state: RunState = RunState.PROPOSED,
    val exit: Int? = null,
    val created: Long = System.currentTimeMillis(),
    val started: Long = 0,
    val ended: Long = 0,
    val lines: Int = 0,
) {
    val over get() = state != RunState.PROPOSED && state != RunState.RUNNING
    val seconds get() = ((if (ended > 0) ended else System.currentTimeMillis()) - started) / 1000.0
}

/** Owns every [Run]. State lives on disk next to the log, so agents without MCP can read both as files. */
class Runs(private val guest: Guest, private val scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    private val _all = MutableStateFlow<Map<String, Run>>(emptyMap())
    val all: StateFlow<Map<String, Run>> = _all

    private val _ended = MutableSharedFlow<Run>(extraBufferCapacity = 64)
    val ended: SharedFlow<Run> = _ended

    private class Live(val proc: Proc, val job: Job)

    private val live = java.util.concurrent.ConcurrentHashMap<String, Live>()
    private val tails = java.util.concurrent.ConcurrentHashMap<String, MutableStateFlow<String>>()

    /** The app process died with these running, so nobody saw them end. */
    fun load() {
        val found = guest.runsDir.listFiles().orEmpty().mapNotNull { d ->
            try {
                json.decodeFromString<Run>(File(d, "run.json").readText())
            } catch (_: Exception) {
                null
            }
        }
        _all.value = found.sortedBy { it.created }.associate { r ->
            val fixed = when (r.state) {
                RunState.RUNNING -> r.copy(state = RunState.LOST, ended = r.started).also(::save)
                else -> r
            }
            r.id to fixed
        }
    }

    operator fun get(id: String): Run? = _all.value[id]

    fun log(id: String) = File(guest.runsDir, "$id/output.log")

    /** The last screenful, live while it runs and from the log afterwards. */
    fun tail(id: String): StateFlow<String> = tails.getOrPut(id) {
        MutableStateFlow(readTail(id, TAIL_CHARS))
    }

    fun propose(
        command: String,
        target: Target = Target.LINUX,
        cwd: String = "",
        why: String = "",
        session: String = "",
        byAgent: Boolean = false,
    ): Run {
        val n = (_all.value.keys.mapNotNull { it.removePrefix("r").toIntOrNull() }.maxOrNull() ?: 0) + 1
        val run = Run("r$n", target, command.trim(), cwd.ifBlank { "/root" }, why, session, byAgent)
        File(guest.runsDir, run.id).mkdirs()
        put(run)
        return run
    }

    /** Only ever called from a tap on a Run button. */
    fun start(id: String, edited: String? = null) {
        val run = this[id] ?: return
        if (run.state != RunState.PROPOSED) return
        val r = run.copy(
            command = edited?.trim()?.ifEmpty { null } ?: run.command,
            state = RunState.RUNNING,
            started = System.currentTimeMillis(),
        )
        put(r)
        val proc = try {
            Proc.start(resolve(r), COLS, ROWS)
        } catch (e: Throwable) {
            log(id).writeText("${e.message}\n")
            (tails[id] ?: tail(id) as MutableStateFlow).value = e.message ?: "failed"
            finish(r.copy(exit = 127), RunState.EXITED)
            return
        }
        live[id] = Live(proc, scope.launch(Dispatchers.IO) { follow(r, proc) })
    }

    private fun resolve(r: Run): Cmd = when (r.target) {
        Target.LINUX -> guest.linux(
            listOf("/bin/bash", "-c", r.command), r.cwd,
            mapOf("POCKETBOLT_RUN" to r.id, "POCKETBOLT_SESSION" to r.session, "COLUMNS" to "$COLS"),
        )
        Target.ANDROID -> guest.android(r.command, r.cwd)
    }

    private suspend fun follow(r: Run, proc: Proc) = withContext(Dispatchers.IO) {
        val tail = tail(r.id) as MutableStateFlow<String>
        tail.value = ""
        val recent = ArrayDeque<String>()
        var recentChars = 0
        var lines = 0
        var written = 0L
        var dirty = false
        val lock = Any()
        val out = log(r.id).bufferedWriter()
        val cleaner = Cleaner { line ->
            lines++
            if (written < MAX_LOG) {
                out.write(line)
                out.write("\n")
                written += line.length + 1
                if (written >= MAX_LOG) out.write("[Pocketbolt stopped logging here: the output passed ${MAX_LOG / 1_000_000} MB]\n")
            }
            recent.addLast(line)
            recentChars += line.length + 1
            while (recentChars > TAIL_CHARS && recent.size > 1) recentChars -= recent.removeFirst().length + 1
            dirty = true
        }

        fun publish() {
            synchronized(lock) {
                if (!dirty) return
                dirty = false
                out.flush()
                val p = cleaner.partial
                tail.value = recent.joinToString("\n") + (if (p.isEmpty()) "" else if (recent.isEmpty()) p else "\n$p")
            }
        }

        val ticker = launch {
            while (isActive) {
                delay(120)
                publish()
            }
        }
        val reader = InputStreamReader(proc.stdout, Charsets.UTF_8)
        val buf = CharArray(8192)
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            synchronized(lock) {
                cleaner.feed(java.nio.CharBuffer.wrap(buf, 0, n))
                dirty = true
            }
        }
        val code = proc.await()
        ticker.cancel()
        synchronized(lock) {
            cleaner.finish()
            dirty = true
        }
        publish()
        out.close()
        try {
            proc.stdin.close()
            proc.stdout.close()
        } catch (_: Exception) {
        }
        live.remove(r.id)
        val stopped = this@Runs[r.id]?.state == RunState.STOPPED
        finish(r.copy(exit = code, lines = lines), if (stopped) RunState.STOPPED else RunState.EXITED)
    }

    private fun finish(r: Run, state: RunState) {
        val done = r.copy(state = state, ended = System.currentTimeMillis())
        put(done)
        _ended.tryEmit(done)
    }

    fun stop(id: String) {
        val l = live[id] ?: return
        this[id]?.let { put(it.copy(state = RunState.STOPPED)) }
        l.proc.interrupt()
        scope.launch {
            delay(800)
            if (live.containsKey(id)) l.proc.stop()
        }
    }

    /** A line of input, for commands that ask something. */
    fun input(id: String, text: String) {
        val p = live[id]?.proc ?: return
        scope.launch(Dispatchers.IO) {
            try {
                p.stdin.write((text + "\n").toByteArray())
                p.stdin.flush()
            } catch (_: Exception) {
            }
        }
    }

    fun dismiss(id: String) {
        val r = this[id] ?: return
        if (r.state == RunState.PROPOSED) put(r.copy(state = RunState.DISMISSED))
    }

    /** A command that was passed over can be had again. Nothing runs until Run is pressed. */
    fun reoffer(id: String) {
        val r = this[id] ?: return
        if (r.state == RunState.DISMISSED) put(r.copy(state = RunState.PROPOSED))
    }

    val running: Boolean get() = live.isNotEmpty()

    /** Suspends until the run satisfies [until]. */
    suspend fun await(id: String, until: (Run) -> Boolean): Run =
        _all.first { m -> m[id]?.let(until) ?: true }[id] ?: throw NoSuchElementException(id)

    fun clearHistory() {
        val gone = _all.value.values.filter { it.over }
        for (r in gone) File(guest.runsDir, r.id).deleteRecursively()
        _all.update { m -> m - gone.map { it.id }.toSet() }
    }

    /** From the end of the log, cut at a line boundary. */
    fun readTail(id: String, chars: Int): String {
        val f = log(id)
        if (!f.exists()) return ""
        val len = f.length()
        f.inputStream().use { i ->
            val from = (len - chars).coerceAtLeast(0)
            i.channel.position(from)
            val s = String(i.readBytes(), Charsets.UTF_8).trimEnd('\n')
            return if (from > 0) s.substringAfter('\n') else s
        }
    }

    fun readLines(id: String, offset: Int, limit: Int): List<String> {
        val f = log(id)
        if (!f.exists()) return emptyList()
        return f.useLines { it.drop(offset).take(limit).toList() }
    }

    private fun put(r: Run) {
        _all.update { it + (r.id to r) }
        save(r)
    }

    private fun save(r: Run) {
        try {
            val d = File(guest.runsDir, r.id).apply { mkdirs() }
            val tmp = File(d, "run.json.tmp")
            tmp.writeText(json.encodeToString(Run.serializer(), r))
            tmp.renameTo(File(d, "run.json"))
        } catch (_: Exception) {
        }
    }

    companion object {
        const val COLS = 100
        const val ROWS = 40
        const val TAIL_CHARS = 12_000
        private const val MAX_LOG = 20_000_000L
    }
}
