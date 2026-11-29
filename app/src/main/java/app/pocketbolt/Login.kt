package app.pocketbolt

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketbolt.guest.Proc
import app.pocketbolt.runs.Cleaner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.InputStreamReader
import java.util.UUID

/**
 * Runs the agent CLI's own sign-in command on a pty. The person signs in in their
 * browser; the CLI keeps its own credentials. Nothing here is written to disk, so
 * a one-time code never ends up in a log an agent can read.
 */
class Login(private val agent: Agent, private val state: AppState) {
    var running by mutableStateOf(false)
        private set
    var output by mutableStateOf("")
        private set
    var url by mutableStateOf<String?>(null)
        private set

    /** A one-time code the CLI printed for typing into that page. */
    var code by mutableStateOf<String?>(null)
        private set
    private var proc: Proc? = null
    private var token = ""

    fun owns(session: String) = running && token.isNotEmpty() && session == token

    /** [byCode]: with the maker's code page, when the CLI has one. */
    fun start(byCode: Boolean = false) {
        if (running) return
        running = true
        output = ""
        url = null
        code = null
        token = "login-" + UUID.randomUUID()
        val spec = agent.spec
        val command = if (byCode && spec.codeLoginCommand.isNotEmpty()) spec.codeLoginCommand else spec.loginCommand
        state.scope.launch(Dispatchers.IO) {
            val lines = ArrayDeque<String>()
            val cleaner = Cleaner {
                lines.addLast(it)
                while (lines.size > 60) lines.removeFirst()
            }
            try {
                // Wide, so the sign-in URL is not folded across lines.
                val p = Proc.start(state.guest.linux(command, env = spec.env + ("POCKETBOLT_SESSION" to token)), 2000, 40)
                proc = p
                val r = InputStreamReader(p.stdout, Charsets.UTF_8)
                val buf = CharArray(4096)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    cleaner.feed(String(buf, 0, n))
                    val text = (lines + cleaner.partial).joinToString("\n").trim()
                    val found = Regex("https://[^\\s\"']+").findAll(text).map { it.value }.maxByOrNull { it.length }
                    state.scope.launch {
                        output = text
                        if (found != null) url = found
                        if (byCode) Regex("\\b[A-Z0-9]{4}-[A-Z0-9]{4,5}\\b").find(text)?.let { code = it.value }
                    }
                }
                p.await()
                p.stdin.close()
            } catch (e: Exception) {
                state.scope.launch { output += "\n${e.message}" }
            }
            proc = null
            val ok = agent.check()
            state.scope.launch {
                running = false
                token = ""
                agent.markSignedIn(ok)
            }
        }
    }

    fun submit(code: String) {
        val p = proc ?: return
        state.scope.launch(Dispatchers.IO) {
            try {
                p.stdin.write((code.trim() + "\r").toByteArray())
                p.stdin.flush()
            } catch (_: Exception) {
            }
        }
    }

    fun cancel() {
        proc?.stop()
    }
}
