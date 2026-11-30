package app.pocketbolt.engine

import app.pocketbolt.guest.Guest
import app.pocketbolt.guest.Proc
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap

object AntigravitySpec : EngineSpec {
    override val id = "antigravity"
    override val label = "Antigravity"
    override val vendor = "Google"
    override val binary = "/root/.local/bin/agy"
    override val downloadMb = 90

    override val installScript = needs("curl" to "curl", "tar" to "tar", "git" to "git") + """
        if command -v agy >/dev/null; then
          agy update
        else
          echo "Running Google's installer (a large download)"
          curl -fsSL https://antigravity.google/cli/install.sh -o /tmp/agy-install.sh
          bash /tmp/agy-install.sh
          rm -f /tmp/agy-install.sh
        fi
        agy --version
    """.trimIndent()

    override val loginCommand = listOf("agy", "acp", "--login")

    // There is no sign-out command; there is an ACP request for it.
    override val logoutCommand = listOf(
        "bash", "-c",
        "{ echo '{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1,\"clientCapabilities\":{}}}'; sleep 3; " +
            "echo '{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"logout\",\"params\":{}}'; sleep 4; } | timeout 25 agy acp",
    )

    override val log = "/root/.gemini/antigravity-cli/log" to "acp-"

    override val env = mapOf(
        // 260 MB must never download by itself on a phone; Settings has an Update button.
        "AGY_CLI_DISABLE_AUTO_UPDATE" to "1",
        // There is no keyring service in the guest.
        "AGY_CLI_FORCE_FILE_TOKEN_STORAGE" to "1",
    )

    override val modes = listOf(
        Choice("auto", "Auto", "Works on its own; Antigravity's reviewer stops risky actions"),
        Choice("default", "Ask first", "Asks before it edits files or runs commands"),
        Choice("accept-edits", "Edit freely", "Edits files without asking; still asks before commands"),
        Choice("plan", "Plan only", "Reads and proposes; changes nothing"),
        FULL_ACCESS,
    )

    /** `agy models` exits 0 either way, so this looks at what it says. It costs no tokens. */
    override fun signedIn(guest: Guest): Boolean {
        val (code, out) = guest.capture(listOf("timeout", "45", "agy", "models"), env)
        return code == 0 && "sign in" !in out.lowercase() && "error" !in out.lowercase()
    }

    override fun create(guest: Guest, opts: LaunchOptions): Engine =
        AcpEngine(label, listOf("agy", "acp") + (if (guest.hasStorageAccess()) listOf("--add-dir", "/sdcard") else emptyList()), env, guest, opts)

    /** ACP has no request for it; print mode answers /usage itself, without a model. */
    override fun limits(guest: Guest): Limits? =
        guest.probe(listOf("agy", "-p", "/usage", "--output-format", "json"), env, emptyList(), 90_000) { if ("status" in it) LimitsOf.antigravity(it, System.currentTimeMillis()) ?: NOTHING_SAID else null }
}

/** Any agent that speaks the Agent Client Protocol on stdio. */
class AcpEngine(
    private val label: String,
    private val argv: List<String>,
    private val env: Map<String, String>,
    private val guest: Guest,
    private val opts: LaunchOptions,
) : Engine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 4096)
    override val events: Flow<EngineEvent> = _events
    override val trace = Trace()
    private var proc: Proc? = null
    private val map = AcpMap()

    private val rpc = JsonRpc(
        "acp", versioned = true,
        onRequest = ::onRequest,
        onNotify = { m, p ->
            // Loading a conversation replays it; the chat already has it.
            if (m == "session/update" && !replaying) map.update(p.o("update")).forEach(::emit)
            else if (m == "session/update") map.update(p.o("update")).filterIsInstance<EngineEvent.Commands>().forEach(::emit)
        },
        onExit = { c, e -> emit(EngineEvent.Exited(c, e)) },
        trace = trace,
    )

    private var modeIds: List<String> = emptyList()
    private var currentMode = ""
    private var session: String? = null
    private var replaying = false
    private var ready = false

    /** Prompts that have not been answered yet. */
    private var open = 0
    private val queued = ArrayDeque<String>()
    private val lock = Any()
    private val asks = ConcurrentHashMap<String, Pair<JsonElement, JsonArray>>()

    private fun emit(e: EngineEvent) = runBlocking { _events.emit(e) }

    override fun start() {
        val p = Proc.start(guest.linux(argv, opts.cwd, env + ("POCKETBOLT_SESSION" to opts.session)))
        proc = p
        rpc.attach(p)
        val init = buildJsonObject {
            put("protocolVersion", 1)
            putJsonObject("clientCapabilities") {
                putJsonObject("fs") { put("readTextFile", false); put("writeTextFile", false) }
                put("terminal", false)
            }
            putJsonObject("clientInfo") { put("name", "pocketbolt"); put("title", "Pocketbolt"); put("version", "0.1.0") }
        }
        rpc.call("initialize", init) { r ->
            r.onFailure(::fail)
            r.onSuccess { emit(EngineEvent.Up); emit(EngineEvent.Status("Opening a conversation")); open(it.o("agentCapabilities")) }
        }
    }

    private fun open(caps: JsonObject) {
        val canResume = "resume" in caps.o("sessionCapabilities")
        val old = opts.resume
        val params = buildJsonObject {
            if (old != null) put("sessionId", old)
            put("cwd", opts.cwd)
            putJsonArray("mcpServers") {
                add(
                    buildJsonObject {
                        put("name", "pocketbolt")
                        put("command", "/pocketbolt/bin/pocketbolt-bridge")
                        putJsonArray("args") { add("mcp") }
                        putJsonArray("env") { add(buildJsonObject { put("name", "POCKETBOLT_SESSION"); put("value", opts.session) }) }
                    },
                )
            }
            if (caps.o("_meta").o("antigravity").o("systemPrompt").b("append")) {
                putJsonObject("_meta") { putJsonObject("antigravity") { putJsonObject("systemPrompt") { put("append", opts.briefing) } } }
            }
        }
        val method = if (old == null) "session/new" else if (canResume) "session/resume" else "session/load"
        replaying = method == "session/load"
        rpc.call(method, params) { r ->
            replaying = false
            r.onFailure { if (old != null && (it as? JsonRpc.Err)?.code.let { c -> c != -32000L && c != -1L }) emit(EngineEvent.Lost) else fail(it) }
            r.onSuccess { ok ->
                val id = ok.s("sessionId") ?: old.orEmpty()
                val models = AcpMap.models(ok)
                if (models.isNotEmpty()) emit(EngineEvent.Models(models))
                val want = opts.model?.ifBlank { null }
                if (want != null) rpc.call("session/set_model", buildJsonObject { put("sessionId", id); put("modelId", want) })
                emit(EngineEvent.Ready(id, want ?: ok.o("models").s("currentModelId").orEmpty()))
                synchronized(lock) { session = id }
                modeIds = ok.o("modes").a("availableModes").mapNotNull { m -> (m as? JsonObject)?.s("id") }
                currentMode = ok.o("modes").s("currentModeId").orEmpty()
                emit(EngineEvent.Status("Choosing the mode"))
                applyMode(native(opts.mode)) { ready = true; pump() }
            }
        }
    }

    private fun fail(e: Throwable) {
        val m = e.message.orEmpty()
        if (e is JsonRpc.Err && e.code == -32000L) emit(EngineEvent.NeedsSignIn("$label is not signed in."))
        synchronized(lock) { open = 0; queued.clear() }
        emit(EngineEvent.TurnEnd(m.ifBlank { "$label refused the request." }, 0.0))
    }

    override fun send(text: String) {
        synchronized(lock) { queued.addLast(text) }
        pump()
    }

    /** A prompt that arrives while another is being worked on steers it. */
    private fun pump() {
        val (id, text) = synchronized(lock) {
            val s = session ?: return
            if (!ready) return
            val t = queued.removeFirstOrNull() ?: return
            open++
            s to t
        }
        emit(EngineEvent.Status("Waiting for the model"))
        val t0 = System.nanoTime()
        val params = buildJsonObject {
            put("sessionId", id)
            putJsonArray("prompt") { add(buildJsonObject { put("type", "text"); put("text", text) }) }
        }
        rpc.call("session/prompt", params) { r ->
            r.onFailure(::fail)
            r.onSuccess {
                map.endTurn()
                val more = synchronized(lock) { open = (open - 1).coerceAtLeast(0); open > 0 }
                if (!more) {
                    val why = it.s("stopReason")
                    val err = when (why) {
                        null, "end_turn", "cancelled" -> null
                        "refusal" -> "$label declined to answer."
                        "max_tokens" -> "$label ran out of room in its context."
                        else -> why
                    }
                    emit(EngineEvent.TurnEnd(err, (System.nanoTime() - t0) / 1e9))
                }
            }
        }
        pump()
    }

    private fun onRequest(id: JsonElement, method: String, p: JsonObject) {
        val key = (id as? JsonPrimitive)?.contentOrNull
        if (method != "session/request_permission" || key == null) return rpc.refuse(id, method)
        if (AcpMap.isOurs(p.o("toolCall"))) return rpc.reply(id, AcpMap.answer(p.a("options"), Answer.Allow))
        asks[key] = id to p.a("options")
        emit(map.ask(key, p))
    }

    override fun answer(id: String, answer: Answer) {
        val (rpcId, options) = asks.remove(id) ?: return
        rpc.reply(rpcId, AcpMap.answer(options, answer))
    }

    override fun interrupt() {
        val s = synchronized(lock) { queued.clear(); session }
        // Nothing has been sent to the model yet, so there is nothing to cancel: end it.
        if (s == null || !ready) {
            emit(EngineEvent.TurnEnd(null, 0.0))
            return close()
        }
        rpc.notify("session/cancel", buildJsonObject { put("sessionId", s) })
        // The protocol requires pending permission requests to be answered when cancelling.
        for ((k, v) in asks.toMap()) {
            asks.remove(k)
            rpc.reply(v.first, buildJsonObject { putJsonObject("outcome") { put("outcome", "cancelled") } })
            emit(EngineEvent.AskGone(k))
        }
    }

    override fun setMode(mode: String) = applyMode(native(mode)) { }

    /** [then] runs once the mode is settled, so that a first prompt never runs in the wrong one. */
    private fun applyMode(mode: String, then: () -> Unit) {
        val s = synchronized(lock) { session } ?: return then()
        val id = AcpMap.modeId(modeIds, mode)
        when {
            id == null -> {
                if (modeIds.isNotEmpty() && mode != "default") emit(EngineEvent.Notice("$label does not offer that mode here. It uses: $currentMode."))
                then()
            }
            id == currentMode -> then()
            else -> rpc.call("session/set_mode", buildJsonObject { put("sessionId", s); put("modeId", id) }) { r ->
                r.onSuccess { currentMode = id }
                r.onFailure { emit(EngineEvent.Notice("$label did not accept that mode: ${it.message}")) }
                then()
            }
        }
    }

    override fun close() {
        val p = proc ?: return
        proc = null
        p.stop()
    }
}

/** ACP session updates -> neutral events. Pure, so it is unit-tested. */
class AcpMap {
    private var serial = 0
    private var key: String? = null
    private var thinking = false
    private val titles = HashMap<String, String>()

    fun endTurn() {
        key = null
    }

    fun update(u: JsonObject): List<EngineEvent> = when (u.s("sessionUpdate")) {
        "agent_message_chunk" -> chunk(u, false)
        "agent_thought_chunk" -> chunk(u, true)
        "tool_call" -> {
            key = null
            val id = u.s("toolCallId").orEmpty()
            val title = ourTitle(u.s("name")) ?: u.s("title")?.ifBlank { null } ?: u.s("kind").orEmpty()
            titles[id] = title
            listOf(EngineEvent.ToolStart(id, name(u), title, detail(u))) + end(u)
        }
        "tool_call_update" -> end(u)
        "available_commands_update" -> listOf(
            EngineEvent.Commands(
                u.a("availableCommands").mapNotNull { e ->
                    val c = e as? JsonObject ?: return@mapNotNull null
                    SlashCommand(c.s("name").orEmpty().removePrefix("/"), c.s("description").orEmpty(), c.o("input").s("hint").orEmpty())
                },
            ),
        )
        else -> emptyList()
    }

    private fun chunk(u: JsonObject, thought: Boolean): List<EngineEvent> {
        val text = u.o("content").s("text") ?: return emptyList()
        if (key == null || thinking != thought) {
            key = "acp-${System.identityHashCode(this)}-${serial++}"
            thinking = thought
        }
        return listOf(EngineEvent.TextDelta(key!!, text, thought))
    }

    private fun end(u: JsonObject): List<EngineEvent> {
        val status = u.s("status")
        if (status != "completed" && status != "failed") {
            // Still running: show what it has printed so far.
            val sofar = if (u.s("sessionUpdate") == "tool_call_update") output(u) else ""
            return if (sofar.isEmpty()) emptyList() else listOf(EngineEvent.ToolOutput(u.s("toolCallId").orEmpty(), sofar))
        }
        return listOf(EngineEvent.ToolEnd(u.s("toolCallId").orEmpty(), detail(u).ifEmpty { raw(u["rawOutput"]) }, status == "failed"))
    }

    private fun ourTitle(name: String?) = when (name) {
        "mcp_pocketbolt_list_runs" -> "Look at recent commands"
        "mcp_pocketbolt_read_run" -> "Read a command's output"
        "mcp_pocketbolt_phone_shell" -> "Run a command on the phone"
        "mcp_pocketbolt_phone_screen" -> "Look at the screen"
        "mcp_pocketbolt_phone_touch" -> "Use the phone"
        else -> null
    }

    private fun name(u: JsonObject) = if (u.s("name") == "mcp_pocketbolt_suggest_command") "mcp__pocketbolt__suggest_command" else when (u.s("kind")) {
        "execute" -> "Bash"
        "edit" -> "Edit"
        "read" -> "Read"
        else -> u.s("kind").orEmpty()
    }

    private fun detail(u: JsonObject): String = u.a("content").joinToString("\n") { e ->
        val c = e as? JsonObject ?: return@joinToString ""
        when (c.s("type")) {
            "content" -> c.o("content").s("text").orEmpty()
            "diff" -> c.s("oldText").orEmpty().lines().filter { it.isNotEmpty() }.joinToString("") { "- $it\n" } +
                c.s("newText").orEmpty().lines().joinToString("\n") { "+ $it" }
            else -> ""
        }
    }.ifBlank { raw(u["rawInput"]) }

    private fun output(u: JsonObject): String = u.a("content").joinToString("\n") { e -> (e as? JsonObject)?.o("content")?.s("text").orEmpty() }.ifBlank { raw(u["rawOutput"]) }

    private fun raw(e: JsonElement?): String = when (e) {
        null, is kotlinx.serialization.json.JsonNull -> ""
        is JsonPrimitive -> e.contentOrNull.orEmpty()
        is JsonObject -> e.s("command") ?: e.s("CommandLine") ?: e.s("output") ?: e.toString()
        else -> e.toString()
    }

    fun ask(id: String, p: JsonObject): EngineEvent.Ask {
        val t = p.o("toolCall")
        val title = t.s("title")?.ifBlank { null } ?: titles[t.s("toolCallId").orEmpty()] ?: "Continue"
        val always = p.a("options").any { (it as? JsonObject)?.s("kind") == "allow_always" }
        return EngineEvent.Ask(id, name(t), title, detail(t), always)
    }

    companion object {
        fun answer(options: JsonArray, a: Answer): JsonObject {
            fun pick(vararg kinds: String) = kinds.firstNotNullOfOrNull { k ->
                options.firstOrNull { (it as? JsonObject)?.s("kind") == k }?.let { (it as JsonObject).s("optionId") }
            }
            val id = when (a) {
                is Answer.Allow, is Answer.Choices -> pick("allow_once")
                is Answer.AllowSession -> pick("allow_always", "allow_once")
                // Never an allow option, whatever the agent offers.
                is Answer.Deny -> pick("reject_once", "reject_always")
            }
            return buildJsonObject {
                putJsonObject("outcome") {
                    if (id == null) put("outcome", "cancelled") else { put("outcome", "selected"); put("optionId", id) }
                }
            }
        }

        /**
         * Pocketbolt's own tools need no second question: suggest_command waits for the
         * person's tap, the phone_ tools ask them, and the others only read run logs. Matched on the exact
         * tool name, never on the title, which is free text.
         */
        fun isOurs(toolCall: JsonObject) = toolCall.s("name") in OURS

        private val OURS = setOf("mcp_pocketbolt_suggest_command", "mcp_pocketbolt_list_runs", "mcp_pocketbolt_read_run", "mcp_pocketbolt_phone_shell", "mcp_pocketbolt_phone_screen", "mcp_pocketbolt_phone_touch")

        /** Agents spell mode ids differently ("accept-edits", "acceptEdits", ".../auto"). */
        fun modeId(available: List<String>, want: String): String? {
            fun norm(s: String) = s.substringAfterLast('/').filter { it.isLetterOrDigit() }.lowercase()
            return available.firstOrNull { it == want } ?: available.firstOrNull { norm(it) == norm(want) }
        }

        fun models(r: JsonObject): List<ModelInfo> {
            val m = r.o("models")
            val list = m.a("availableModels").mapNotNull { e ->
                (e as? JsonObject)?.let { ModelInfo(it.s("modelId").orEmpty(), it.s("name").orEmpty(), it.s("description").orEmpty()) }
            }
            if (list.isEmpty()) return emptyList()
            val cur = list.firstOrNull { it.id == m.s("currentModelId") }
            return listOf(ModelInfo("", "Default", cur?.label.orEmpty())) + list
        }
    }
}
