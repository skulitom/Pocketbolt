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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap

object CodexSpec : EngineSpec {
    override val id = "codex"
    override val label = "Codex"
    override val vendor = "OpenAI"
    override val binary = "/root/.local/bin/codex"
    override val downloadMb = 200

    override val installScript = needs("curl" to "curl", "tar" to "tar", "git" to "git", "rg" to "ripgrep", "zstd" to "zstd") + """
        echo "Running OpenAI's installer (a large download)"
        curl -fsSL https://chatgpt.com/codex/install.sh -o /tmp/codex-install.sh
        CODEX_NON_INTERACTIVE=1 sh /tmp/codex-install.sh
        rm -f /tmp/codex-install.sh
        codex --version
    """.trimIndent()

    override val loginCommand = listOf("codex", "login")
    override val codeLoginCommand = listOf("codex", "login", "--device-auth")
    override val logoutCommand = listOf("codex", "logout")

    /**
     * Codex's own sandbox needs user namespaces or Landlock, which Android's kernel
     * does not offer to apps, so it is off and approvals are the only gate. The policy
     * is always "untrusted", which raises one for anything but known read-only
     * commands; the mode decides who answers it. Codex's looser policies would raise
     * none at all without a sandbox, so they are not offered.
     */
    override val modes = listOf(
        Choice("auto", "Auto", "Works on its own; Codex's reviewer stops risky actions"),
        Choice("ask", "Ask first", "Asks you before it edits files or runs anything that could change something"),
        FULL_ACCESS,
    )

    internal fun reviewer(mode: String) = if (mode == "auto") "auto_review" else "user"

    override fun signedIn(guest: Guest) = guest.capture(listOf("codex", "login", "status")).first == 0

    override fun create(guest: Guest, opts: LaunchOptions): Engine = CodexEngine(guest, opts)

    override fun limits(guest: Guest): Limits? = guest.probe(
        listOf("codex", "app-server", "-c", "check_for_update_on_startup=false"),
        env,
        listOf(
            """{"id":1,"method":"initialize","params":{"clientInfo":{"name":"pocketbolt","title":"Pocketbolt","version":"0.1.0"}}}""",
            """{"method":"initialized"}""",
            """{"id":2,"method":"account/rateLimits/read","params":{"excludeResetCreditDetails":true}}""",
        ),
        90_000,
    ) { m -> if (m.i("id") != 2) null else m.o("result").takeIf { "rateLimits" in it }?.let { LimitsOf.codex(it, System.currentTimeMillis()) } ?: NOTHING_SAID }
}

/** `codex app-server`. Types checked against `codex app-server generate-ts` of 0.172.0. */
class CodexEngine(private val guest: Guest, private val opts: LaunchOptions) : Engine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 4096)
    override val events: Flow<EngineEvent> = _events
    override val trace = Trace()
    private var proc: Proc? = null

    private val rpc = JsonRpc(
        "codex", versioned = false,
        onRequest = ::onRequest,
        onNotify = { m, p -> CodexMap.notification(m, p).forEach(::emit).also { track(m, p) } },
        onExit = { c, e -> emit(EngineEvent.Exited(c, e)) },
        trace = trace,
    )

    @Volatile private var mode = opts.mode
    private var thread: String? = null
    private var turn: String? = null
    private val queued = ArrayDeque<String>()
    private val asks = ConcurrentHashMap<String, Pair<JsonElement, String>>()
    private val skills = ConcurrentHashMap<String, String>()

    private fun emit(e: EngineEvent) = runBlocking { _events.emit(e) }

    override fun start() {
        val argv = listOf(
            "codex", "app-server",
            "-c", "mcp_servers.pocketbolt.command=\"/pocketbolt/bin/pocketbolt-bridge\"",
            "-c", "mcp_servers.pocketbolt.args=[\"mcp\"]",
            "-c", "mcp_servers.pocketbolt.env={POCKETBOLT_SESSION=\"${opts.session}\"}",
            // suggest_command waits for a person.
            "-c", "mcp_servers.pocketbolt.tool_timeout_sec=3600",
            "-c", "check_for_update_on_startup=false",
        )
        val p = Proc.start(guest.linux(argv, opts.cwd, CodexSpec.env + ("POCKETBOLT_SESSION" to opts.session)))
        proc = p
        rpc.attach(p)
        val init = buildJsonObject {
            putJsonObject("clientInfo") { put("name", "pocketbolt"); put("title", "Pocketbolt"); put("version", "0.1.0") }
        }
        rpc.call("initialize", init) { r ->
            r.onFailure { emit(EngineEvent.TurnEnd(it.message, 0.0)) }
            r.onSuccess {
                rpc.notify("initialized")
                emit(EngineEvent.Up)
                emit(EngineEvent.Status("Opening a conversation"))
                askLimits()
                rpc.call("model/list", EMPTY) { m -> m.onSuccess { emit(EngineEvent.Models(CodexMap.models(it))) } }
                rpc.call("skills/list", buildJsonObject { putJsonArray("cwds") { add(opts.cwd) } }) { s ->
                    emit(EngineEvent.Commands(CodexMap.commands(s.getOrDefault(EMPTY), skills)))
                }
                openThread()
            }
        }
    }

    private fun openThread() {
        val params = buildJsonObject {
            opts.resume?.let { put("threadId", it) }
            put("cwd", opts.cwd)
            put("approvalPolicy", "untrusted")
            put("approvalsReviewer", CodexSpec.reviewer(mode))
            put("sandbox", "danger-full-access")
            put("developerInstructions", opts.briefing)
            opts.model?.ifBlank { null }?.let { put("model", it) }
        }
        rpc.call(if (opts.resume == null) "thread/start" else "thread/resume", params) { r ->
            r.onFailure { if (opts.resume != null && (it as? JsonRpc.Err)?.code != -1L) emit(EngineEvent.Lost) else fail(it) }
            r.onSuccess {
                val id = it.o("thread").s("id").orEmpty()
                emit(EngineEvent.Ready(id, it.s("model").orEmpty()))
                val first = synchronized(queued) {
                    thread = id
                    queued.toList().also { queued.clear() }
                }
                first.forEach(::turn)
            }
        }
    }

    private fun fail(e: Throwable) {
        val m = e.message.orEmpty()
        if (m.contains("not logged in", true) || m.contains("401") || m.contains("unauthorized", true)) emit(EngineEvent.NeedsSignIn(m))
        emit(EngineEvent.TurnEnd(m.ifBlank { "Codex refused the request." }, 0.0))
    }

    override fun send(text: String) {
        synchronized(queued) {
            if (thread == null) {
                queued.addLast(text)
                return
            }
        }
        turn(text)
    }

    private fun turn(text: String) {
        val t = thread ?: return
        val word = text.substringBefore(' ').trim()
        val rest = text.substringAfter(' ', "").trim()
        when {
            word == "/compact" -> return rpc.call("thread/compact/start", buildJsonObject { put("threadId", t) }) { it.onFailure(::fail) }
            word == "/review" -> return rpc.call(
                "review/start",
                buildJsonObject {
                    put("threadId", t)
                    putJsonObject("target") {
                        if (rest.isEmpty()) put("type", "uncommittedChanges")
                        else { put("type", "custom"); put("instructions", rest) }
                    }
                },
            ) { it.onFailure(::fail) }
        }
        val skill = if (word.startsWith("/")) skills[word.drop(1)] else null
        val input = buildJsonArray {
            if (skill != null) add(buildJsonObject { put("type", "skill"); put("name", word.drop(1)); put("path", skill) })
            add(
                buildJsonObject {
                    put("type", "text")
                    put("text", if (skill != null) rest.ifEmpty { "Use the ${word.drop(1)} skill." } else text)
                    put("text_elements", JsonArray(emptyList()))
                },
            )
        }
        val active = turn
        if (active != null) {
            val p = buildJsonObject { put("threadId", t); put("expectedTurnId", active); put("input", input) }
            // It may have ended in the meantime: then this is simply the next turn.
            rpc.call("turn/steer", p) { r -> r.onFailure { startTurn(t, input) } }
        } else {
            startTurn(t, input)
        }
    }

    private fun startTurn(t: String, input: JsonArray) {
        emit(EngineEvent.Status("Waiting for the model"))
        val p = buildJsonObject {
            put("threadId", t)
            put("input", input)
            put("approvalsReviewer", CodexSpec.reviewer(mode))
            opts.effort?.ifBlank { null }?.let { put("effort", it) }
        }
        rpc.call("turn/start", p) { it.onFailure(::fail) }
    }

    private fun track(method: String, p: JsonObject) {
        when (method) {
            "turn/started" -> turn = p.o("turn").s("id")
            "turn/completed" -> turn = null
            "serverRequest/resolved" -> {
                val id = (p["requestId"] as? JsonPrimitive)?.contentOrNull ?: return
                if (asks.remove(id) != null) emit(EngineEvent.AskGone(id))
            }
        }
    }

    private fun onRequest(id: JsonElement, method: String, p: JsonObject) {
        val key = (id as? JsonPrimitive)?.contentOrNull ?: return rpc.refuse(id, method)
        if (method == "mcpServer/elicitation/request" && p.s("serverName") == "pocketbolt") {
            // Codex asks before any MCP tool. Ours either ask the person themselves or only read run logs.
            return rpc.reply(id, buildJsonObject { put("action", "accept"); putJsonObject("content") { }; put("_meta", kotlinx.serialization.json.JsonNull) })
        }
        val ask = CodexMap.ask(key, method, p) ?: return rpc.refuse(id, method)
        asks[key] = id to method
        emit(ask)
    }

    override fun answer(id: String, answer: Answer) {
        val (rpcId, method) = asks.remove(id) ?: return
        rpc.reply(rpcId, CodexMap.answer(method, answer))
    }

    override fun interrupt() {
        val t = thread
        val u = turn
        if (t == null || u == null) {
            emit(EngineEvent.TurnEnd(null, 0.0))
            return close()
        }
        rpc.call("turn/interrupt", buildJsonObject { put("threadId", t); put("turnId", u) })
    }

    override fun askLimits(): Boolean {
        if (proc == null) return false
        rpc.call("account/rateLimits/read", buildJsonObject { put("excludeResetCreditDetails", true) }) { r ->
            r.onSuccess { if ("rateLimits" in it) emit(EngineEvent.Usage(LimitsOf.codex(it, System.currentTimeMillis()))) }
        }
        return true
    }

    /** Applies from the next turn. */
    override fun setMode(mode: String) {
        this.mode = mode
    }

    override fun close() {
        val p = proc ?: return
        proc = null
        p.stop()
    }

    private companion object {
        val EMPTY = JsonObject(emptyMap())
    }
}

/** Codex's messages -> neutral events. Pure, so it is unit-tested. */
object CodexMap {
    fun models(r: JsonObject): List<ModelInfo> {
        val all = r.a("data").mapNotNull { it as? JsonObject }.filter { !it.b("hidden") }
        if (all.isEmpty()) return emptyList()
        fun efforts(m: JsonObject) = m.a("supportedReasoningEfforts").mapNotNull { (it as? JsonObject)?.s("reasoningEffort") }
        val def = all.firstOrNull { it.b("isDefault") } ?: all.first()
        return listOf(ModelInfo("", "Default", def.s("displayName").orEmpty(), efforts(def))) +
            all.map { ModelInfo(it.s("model") ?: it.s("id").orEmpty(), it.s("displayName").orEmpty(), it.s("description").orEmpty(), efforts(it)) }
    }

    fun commands(r: JsonObject, paths: MutableMap<String, String>): List<SlashCommand> = listOf(
        SlashCommand("compact", "Summarise the conversation so far to free up context"),
        SlashCommand("review", "Review uncommitted changes, or whatever you describe", "[instructions]"),
    ) + r.a("data").flatMap { (it as? JsonObject)?.a("skills") ?: JsonArray(emptyList()) }.mapNotNull { e ->
        val s = e as? JsonObject ?: return@mapNotNull null
        val name = s.s("name") ?: return@mapNotNull null
        if ((s["enabled"] as? JsonPrimitive)?.contentOrNull == "false") return@mapNotNull null
        paths[name] = s.s("path").orEmpty()
        SlashCommand(name, s.s("shortDescription") ?: s.s("description").orEmpty(), "[instructions]")
    }

    fun notification(method: String, p: JsonObject): List<EngineEvent> = when (method) {
        "item/agentMessage/delta" -> listOf(EngineEvent.TextDelta(p.s("itemId").orEmpty(), p.s("delta").orEmpty(), false))
        "item/plan/delta" -> listOf(EngineEvent.TextDelta(p.s("itemId").orEmpty(), p.s("delta").orEmpty(), false))
        "item/reasoning/summaryTextDelta" -> listOf(EngineEvent.TextDelta(p.s("itemId").orEmpty(), p.s("delta").orEmpty(), true))
        "item/started" -> started(p.o("item"))
        "item/completed" -> completed(p.o("item"))
        "turn/completed" -> {
            val t = p.o("turn")
            val err = t.o("error").s("message")
            val secs = (t["durationMs"] as? JsonPrimitive)?.doubleOrNull?.div(1000) ?: 0.0
            val out = mutableListOf<EngineEvent>()
            if (err != null && (err.contains("401") || err.contains("not logged in", true))) out += EngineEvent.NeedsSignIn(err)
            out += EngineEvent.TurnEnd(if (t.s("status") == "failed") err ?: "The turn failed." else null, secs)
            out
        }
        "item/autoApprovalReview/completed" -> p.o("review").let { r ->
            if (r.s("status") != "denied") emptyList()
            else listOf(EngineEvent.Notice("Codex's reviewer stopped an action" + (r.s("rationale")?.let { ": $it" } ?: ".")))
        }
        "account/rateLimits/updated" -> LimitsOf.codexUpdate(p).let { if (it.isEmpty()) emptyList() else listOf(EngineEvent.Usage(null, it)) }
        "thread/compacted" -> listOf(EngineEvent.Notice("The conversation was compacted to free up space."))
        "error" -> if (p.b("willRetry")) emptyList() else listOfNotNull(p.o("error").s("message")?.let { EngineEvent.Notice(it) })
        else -> emptyList()
    }

    private fun started(i: JsonObject): List<EngineEvent> {
        val id = i.s("id").orEmpty()
        return when (i.s("type")) {
            "commandExecution" -> i.s("command").orEmpty().let { listOf(EngineEvent.ToolStart(id, "Bash", it.lineSequence().first(), it)) }
            "fileChange" -> listOf(EngineEvent.ToolStart(id, "Edit", "Edit " + paths(i), diff(i)))
            "mcpToolCall" -> listOf(
                EngineEvent.ToolStart(
                    id, "mcp__${i.s("server")}__${i.s("tool")}",
                    if (i.s("server") == "pocketbolt") Describe.title("mcp__pocketbolt__${i.s("tool")}", i.o("arguments")) else "${i.s("server")}: ${i.s("tool")}",
                    i["arguments"]?.toString().orEmpty(),
                ),
            )
            "webSearch" -> listOf(EngineEvent.ToolStart(id, "WebSearch", "Search the web: ${i.s("query").orEmpty()}", ""))
            "imageView" -> listOf(EngineEvent.ToolStart(id, "Read", "Look at ${i.s("path")}", ""))
            else -> emptyList()
        }
    }

    private fun completed(i: JsonObject): List<EngineEvent> {
        val id = i.s("id").orEmpty()
        return when (i.s("type")) {
            "agentMessage", "plan" -> i.s("text").orEmpty().let { if (it.isBlank()) emptyList() else listOf(EngineEvent.TextDone(id, it, false)) }
            "reasoning" -> {
                val t = i.a("summary").joinToString("\n\n") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
                if (t.isBlank()) emptyList() else listOf(EngineEvent.TextDone(id, t, true))
            }
            "commandExecution" -> {
                val code = (i["exitCode"] as? JsonPrimitive)?.doubleOrNull?.toInt()
                val bad = i.s("status") == "failed" || i.s("status") == "declined" || (code != null && code != 0)
                listOf(EngineEvent.ToolEnd(id, i.s("aggregatedOutput").orEmpty(), bad))
            }
            "fileChange" -> listOf(EngineEvent.ToolEnd(id, "", i.s("status") != "completed"))
            "mcpToolCall" -> {
                val text = i.o("result").a("content").joinToString("\n") { (it as? JsonObject)?.s("text").orEmpty() }
                listOf(EngineEvent.ToolEnd(id, text.ifEmpty { i.o("error").s("message").orEmpty() }, i.s("status") == "failed"))
            }
            "webSearch", "imageView" -> listOf(EngineEvent.ToolEnd(id, "", false))
            else -> emptyList()
        }
    }

    private fun paths(i: JsonObject) = i.a("changes").mapNotNull { (it as? JsonObject)?.s("path") }.joinToString(", ")
    private fun diff(i: JsonObject) = i.a("changes").mapNotNull { (it as? JsonObject)?.s("diff") }.joinToString("\n")

    fun ask(id: String, method: String, p: JsonObject): EngineEvent.Ask? = when (method) {
        "item/commandExecution/requestApproval" -> {
            val cmd = p.s("command").orEmpty()
            EngineEvent.Ask(id, "Bash", p.s("reason") ?: cmd.lineSequence().firstOrNull().orEmpty(), cmd, true)
        }
        // The change itself is in the fileChange card just above.
        "item/fileChange/requestApproval" -> EngineEvent.Ask(id, "Edit", p.s("reason") ?: "Make the file changes shown above", "", true)
        "mcpServer/elicitation/request" -> EngineEvent.Ask(id, "mcp", "${p.s("serverName")}: ${p.s("message")}", "", false)
        "item/tool/requestUserInput" -> EngineEvent.Ask(
            id, "AskUserQuestion", "Question", "", false,
            p.a("questions").mapNotNull { e ->
                val q = e as? JsonObject ?: return@mapNotNull null
                Question(
                    q.s("question").orEmpty(), q.s("id").orEmpty(),
                    q.a("options").mapNotNull { o -> (o as? JsonObject)?.let { Choice(it.s("label").orEmpty(), it.s("label").orEmpty(), it.s("description").orEmpty()) } },
                    false,
                )
            }.also { questionIds[id] = it.associate { q -> q.text to q.header } },
        )
        else -> null
    }

    private val questionIds = ConcurrentHashMap<String, Map<String, String>>()

    fun answer(method: String, a: Answer): JsonObject = when (method) {
        "item/commandExecution/requestApproval", "item/fileChange/requestApproval" -> buildJsonObject {
            put("decision", when (a) { is Answer.Allow -> "accept"; is Answer.AllowSession -> "acceptForSession"; else -> "decline" })
        }
        "mcpServer/elicitation/request" -> buildJsonObject {
            val yes = a is Answer.Allow || a is Answer.AllowSession
            put("action", if (yes) "accept" else "decline")
            if (yes) putJsonObject("content") { } else put("content", kotlinx.serialization.json.JsonNull)
            put("_meta", kotlinx.serialization.json.JsonNull)
        }
        "item/tool/requestUserInput" -> buildJsonObject {
            putJsonObject("answers") {
                if (a is Answer.Choices) {
                    val ids = questionIds.values.firstOrNull { m -> m.keys.containsAll(a.byQuestion.keys) }.orEmpty()
                    for ((q, v) in a.byQuestion) putJsonObject(ids[q] ?: q) { putJsonArray("answers") { add(v) } }
                }
            }
        }
        else -> JsonObject(emptyMap())
    }
}
