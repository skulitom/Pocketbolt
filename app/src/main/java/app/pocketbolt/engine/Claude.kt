package app.pocketbolt.engine

import app.pocketbolt.guest.Guest
import app.pocketbolt.guest.Proc
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

object ClaudeSpec : EngineSpec {
    override val id = "claude"
    override val label = "Claude Code"
    override val vendor = "Anthropic"
    override val binary = "/root/.local/bin/claude"
    override val downloadMb = 140

    // Anthropic's own installer, unmodified: the binary comes from Anthropic, is
    // verified against its manifest, and is never redistributed by this app.
    // zstd is what makes the installer pick the compressed download.
    override val installScript = needs("curl" to "curl", "zstd" to "zstd", "git" to "git", "rg" to "ripgrep") + """
        echo "Running Anthropic's installer (a large download)"
        curl -fsSL https://claude.ai/install.sh -o /tmp/claude-install.sh
        bash /tmp/claude-install.sh
        rm -f /tmp/claude-install.sh
        claude --version
    """.trimIndent()

    override val loginCommand = listOf("claude", "auth", "login")
    override val logoutCommand = listOf("claude", "auth", "logout")

    override val env = mapOf(
        // A 140 MB download must never start by itself on a phone; Settings has an Update button.
        "DISABLE_AUTOUPDATER" to "1",
        // Under proot a system ripgrep behaves better than the embedded one.
        "USE_BUILTIN_RIPGREP" to "0",
        // suggest_command waits for a person.
        "MCP_TOOL_TIMEOUT" to "3600000",
        "MCP_TIMEOUT" to "60000",
    )

    override fun signedIn(guest: Guest) = guest.capture(listOf("claude", "auth", "status"), env).first == 0

    override val modes = listOf(
        Choice("auto", "Auto", "Works on its own; Claude Code's reviewer stops risky actions"),
        Choice("default", "Ask first", "Asks before it edits files or runs commands"),
        Choice("acceptEdits", "Edit freely", "Edits files without asking; still asks before commands"),
        Choice("plan", "Plan only", "Reads and proposes; changes nothing"),
        FULL_ACCESS,
    )

    override fun create(guest: Guest, opts: LaunchOptions): Engine = ClaudeEngine(guest, opts)

    override fun limits(guest: Guest): Limits? = guest.probe(
        listOf("claude", "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--strict-mcp-config", "--setting-sources", "", "--no-session-persistence"),
        env,
        listOf(
            """{"type":"control_request","request_id":"i","request":{"subtype":"initialize"}}""",
            """{"type":"control_request","request_id":"u","request":{"subtype":"get_usage","skip_behaviors":true}}""",
        ),
        90_000,
    ) { m ->
        val r = m.o("response")
        if (r.s("request_id") != "u") null else r.o("response").takeIf { LimitsOf.CLAUDE_MARK in it }?.let { LimitsOf.claude(it, System.currentTimeMillis()) } ?: NOTHING_SAID
    }
}

/** `claude -p` with both stream-json directions and the stdio control protocol. */
class ClaudeEngine(private val guest: Guest, private val opts: LaunchOptions) : Engine {
    private val _events = MutableSharedFlow<EngineEvent>(
        replay = 0, extraBufferCapacity = 4096, onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val events: Flow<EngineEvent> = _events
    override val trace = Trace()

    private var proc: Proc? = null
    private val writeLock = Any()
    private val parser = ClaudeParser()

    override fun start() {
        val mcp = buildJsonObject {
            putJsonObject("mcpServers") {
                putJsonObject("pocketbolt") {
                    put("type", "stdio")
                    put("command", "/pocketbolt/bin/pocketbolt-bridge")
                    putJsonArray("args") { add("mcp") }
                    putJsonObject("env") { put("POCKETBOLT_SESSION", opts.session) }
                }
            }
        }.toString()
        val argv = buildList {
            add("claude")
            add("-p")
            addAll(listOf("--input-format", "stream-json", "--output-format", "stream-json"))
            add("--verbose")
            add("--include-partial-messages")
            // Permission prompts come back to us as control_request/can_use_tool.
            // ("--permission-prompts host" alone denies them instead.)
            addAll(listOf("--permission-prompt-tool", "stdio"))
            addAll(listOf("--permission-mode", native(opts.mode)))
            addAll(listOf("--tools", TOOLS))
            addAll(listOf("--mcp-config", mcp))
            // Otherwise every chat gets the account's connectors (mail, calendar, drive):
            // some 55k tokens of tools, in reach of an agent that reads arbitrary files.
            if (!opts.connectors) add("--strict-mcp-config")
            // Safe without asking: suggest_command and the phone_ tools ask the person themselves, the rest only read run logs.
            addAll(listOf("--allowedTools", "mcp__pocketbolt"))
            addAll(listOf("--append-system-prompt", opts.briefing))
            if (guest.hasStorageAccess()) addAll(listOf("--add-dir", "/sdcard"))
            opts.model?.ifBlank { null }?.let { addAll(listOf("--model", it)) }
            opts.effort?.ifBlank { null }?.let { addAll(listOf("--effort", it)) }
            opts.resume?.let { addAll(listOf("--resume", it)) }
        }
        val p = Proc.start(guest.linux(argv, opts.cwd, ClaudeSpec.env + ("POCKETBOLT_SESSION" to opts.session)))
        proc = p

        val stderr = StringBuilder()
        val errReader = thread(name = "claude-err", isDaemon = true) {
            try {
                p.stderr!!.bufferedReader().forEachLine { l ->
                    trace.add(Trace.Kind.ERR, l)
                    synchronized(stderr) {
                        stderr.append(l).append('\n')
                        if (stderr.length > 8000) stderr.delete(0, stderr.length - 8000)
                    }
                }
            } catch (_: Exception) {
            }
        }
        thread(name = "claude-out", isDaemon = true) {
            runBlocking {
                try {
                    p.stdout.bufferedReader().forEachLine { line ->
                        trace.add(Trace.Kind.IN, line)
                        // One message that cannot be dealt with must not be the last one that is read.
                        try {
                            val r = parser.parse(line)
                            r.reply?.let(::write)
                            r.events.forEach { runBlocking { _events.emit(it) } }
                        } catch (e: Exception) {
                            trace.add(Trace.Kind.NOTE, "Could not deal with the message above: $e")
                        }
                    }
                } catch (_: Exception) {
                }
                val code = p.await()
                errReader.join(1000)
                _events.emit(EngineEvent.Exited(code, synchronized(stderr) { stderr.toString() }))
            }
        }
        control("initialize")
    }

    override fun send(text: String) = write(
        buildJsonObject {
            put("type", "user")
            putJsonObject("message") {
                put("role", "user")
                putJsonArray("content") {
                    add(buildJsonObject { put("type", "text"); put("text", text) })
                }
            }
        },
    )

    override fun interrupt() = control("interrupt")

    override fun setMode(mode: String) = control("set_permission_mode") { put("mode", native(mode)) }

    override fun answer(id: String, answer: Answer) {
        val ask = parser.pending.remove(id) ?: return
        val body = when (answer) {
            is Answer.Allow -> allow(ask.input)
            is Answer.AllowSession -> allow(ask.input, ask.suggestions)
            is Answer.Choices -> allow(
                JsonObject(
                    ask.input + ("answers" to buildJsonObject { answer.byQuestion.forEach { (k, v) -> put(k, v) } }),
                ),
            )
            is Answer.Deny -> buildJsonObject {
                put("behavior", "deny")
                put("message", answer.reason.ifBlank { "The user declined this." })
            }
        }
        write(controlResponse(id, body))
    }

    private fun allow(input: JsonObject, updates: JsonArray? = null) = buildJsonObject {
        put("behavior", "allow")
        put("updatedInput", input)
        if (updates != null && updates.isNotEmpty()) put("updatedPermissions", updates)
    }

    /** Detached: what the person sends meanwhile does not wait for the answer. */
    override fun askLimits(): Boolean {
        if (proc == null) return false
        control("get_usage") { put("skip_behaviors", true); put("detached", true) }
        return true
    }

    override fun close() {
        val p = proc ?: return
        proc = null
        synchronized(writeLock) {
            try {
                p.stdin.close()
            } catch (_: Exception) {
            }
        }
        p.stop()
    }

    private fun control(subtype: String, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = write(
        buildJsonObject {
            put("type", "control_request")
            put("request_id", UUID.randomUUID().toString())
            putJsonObject("request") {
                put("subtype", subtype)
                more()
            }
        },
    )

    private fun write(o: JsonObject) {
        val p = proc ?: return
        trace.add(Trace.Kind.OUT, o.toString())
        synchronized(writeLock) {
            try {
                p.stdin.write((o.toString() + "\n").toByteArray())
                p.stdin.flush()
            } catch (_: Exception) {
                // The reader thread reports the exit.
            }
        }
    }

    private companion object {
        const val TOOLS = "Bash,BashOutput,KillShell,Read,Edit,Write,Glob,Grep,NotebookEdit,WebFetch,WebSearch," +
            "AskUserQuestion,TodoWrite,Task,Skill,ExitPlanMode"
    }
}

internal fun controlResponse(id: String, body: JsonObject) = buildJsonObject {
    put("type", "control_response")
    putJsonObject("response") {
        put("subtype", "success")
        put("request_id", id)
        put("response", body)
    }
}

/** Claude's stdout lines -> neutral events. No Android types, so it is unit-tested on recorded lines. */
class ClaudeParser {
    class Pending(val input: JsonObject, val suggestions: JsonArray)

    class Result(val events: List<EngineEvent>, val reply: JsonObject? = null)

    val pending = ConcurrentHashMap<String, Pending>()

    private val json = Json { ignoreUnknownKeys = true }
    private var message = ""
    private val streamed = HashMap<String, StringBuilder>()
    private val blockType = HashMap<Int, String>()

    /** Streamed blocks of the current message that have not had their final text yet, oldest first. */
    private val open = ArrayDeque<Pair<String, String>>()
    private var serial = 0
    private var lastModel = ""

    fun parse(line: String): Result {
        val m = try {
            json.parseToJsonElement(line).jsonObject
        } catch (_: Exception) {
            return Result(emptyList())
        }
        return when (m.s("type")) {
            "system" -> Result(system(m))
            "stream_event" -> Result(if (m.s("parent_tool_use_id") != null) emptyList() else stream(m.o("event")))
            "assistant" -> Result(assistant(m))
            "user" -> Result(toolResults(m))
            "result" -> Result(result(m))
            "control_request" -> control(m)
            "control_response" -> Result(handshake(m.o("response").o("response")))
            "control_cancel_request" -> {
                val id = m.s("request_id").orEmpty()
                pending.remove(id)
                Result(listOf(EngineEvent.AskGone(id)))
            }
            "rate_limit_event" -> Result(rateLimit(m.o("rate_limit_info")))
            else -> Result(emptyList())
        }
    }

    /** The reply to "initialize": what this account and this version can do. */
    private fun handshake(r: JsonObject): List<EngineEvent> {
        if (LimitsOf.CLAUDE_MARK in r) return listOfNotNull(LimitsOf.claude(r, System.currentTimeMillis())?.let { EngineEvent.Usage(it) })
        val out = mutableListOf<EngineEvent>()
        val commands = r.a("commands").mapNotNull { e ->
            (e as? JsonObject)?.let { SlashCommand(it.s("name").orEmpty(), it.s("description").orEmpty(), it.s("argumentHint").orEmpty()) }
        }
        if (commands.isNotEmpty()) out += EngineEvent.Commands(commands)
        val models = r.a("models").mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val efforts = m.a("supportedEffortLevels").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val id = m.s("value").orEmpty()
            // "Default (recommended)" / "Opus 5.5 - Best for ...": say which model that is.
            if (id == "default") ModelInfo("", "Default", m.s("description").orEmpty().substringBefore(" \u00b7"), efforts)
            else ModelInfo(id, m.s("displayName").orEmpty(), m.s("description").orEmpty(), efforts)
        }
        if (models.isNotEmpty()) out += EngineEvent.Models(models)
        if (out.isNotEmpty()) out += EngineEvent.Up
        return out
    }

    private fun system(m: JsonObject): List<EngineEvent> = when (m.s("subtype")) {
        "init" -> {
            lastModel = m.s("model").orEmpty()
            listOf(EngineEvent.Ready(m.s("session_id").orEmpty(), lastModel))
        }
        "compact_boundary" -> listOf(EngineEvent.Notice("The conversation was compacted to free up space."))
        else -> emptyList()
    }

    private fun stream(e: JsonObject): List<EngineEvent> {
        when (e.s("type")) {
            "message_start" -> {
                message = e.o("message").s("id") ?: "m${serial++}"
                streamed.clear()
                blockType.clear()
                open.clear()
            }
            "content_block_start" -> {
                val i = e.i("index")
                val type = e.o("content_block").s("type").orEmpty()
                blockType[i] = type
                if (type == "text" || type == "thinking") {
                    val key = "$message:$i"
                    streamed[key] = StringBuilder()
                    open.addLast(key to type)
                }
            }
            "content_block_delta" -> {
                val i = e.i("index")
                val type = blockType[i] ?: return emptyList()
                val d = e.o("delta")
                val text = d.s("text") ?: d.s("thinking") ?: return emptyList()
                if (type != "text" && type != "thinking") return emptyList()
                val key = "$message:$i"
                streamed.getOrPut(key) { StringBuilder() }.append(text)
                return listOf(EngineEvent.TextDelta(key, text, type == "thinking"))
            }
        }
        return emptyList()
    }

    private fun assistant(m: JsonObject): List<EngineEvent> {
        val out = mutableListOf<EngineEvent>()
        if (m.s("parent_tool_use_id") != null) return out // a subagent's own work: its Task card shows the result
        val error = m.s("error")
        val auth = error != null && (error.contains("auth") || error == "oauth_org_not_allowed")
        for (b in m.o("message").a("content")) {
            val c = b as? JsonObject ?: continue
            when (val type = c.s("type")) {
                "text", "thinking" -> {
                    val text = (c.s("text") ?: c.s("thinking")).orEmpty()
                    if (auth) {
                        out += EngineEvent.NeedsSignIn(text)
                        continue
                    }
                    // Assistant messages arrive one block at a time, in order.
                    val at = open.indexOfFirst { it.second == type }
                    val key = if (at >= 0) open.removeAt(at).first else "m${serial++}:0"
                    if (text.isNotBlank()) out += EngineEvent.TextDone(key, text, type == "thinking")
                }
                "tool_use" -> {
                    val name = c.s("name").orEmpty()
                    val input = c.o("input")
                    out += EngineEvent.ToolStart(c.s("id").orEmpty(), name, Describe.title(name, input), Describe.detail(name, input))
                }
            }
        }
        return out
    }

    private fun toolResults(m: JsonObject): List<EngineEvent> {
        if (m.s("parent_tool_use_id") != null) return emptyList()
        return m.o("message").a("content").mapNotNull { b ->
            val c = b as? JsonObject ?: return@mapNotNull null
            if (c.s("type") != "tool_result") return@mapNotNull null
            EngineEvent.ToolEnd(c.s("tool_use_id").orEmpty(), textOf(c["content"]), c.b("is_error"))
        }
    }

    private fun textOf(e: JsonElement?): String = when (e) {
        is JsonPrimitive -> e.contentOrNull.orEmpty()
        is JsonArray -> e.joinToString("\n") { p ->
            val o = p as? JsonObject
            when (o?.s("type")) {
                "text" -> o.s("text").orEmpty()
                null -> ""
                else -> "[${o.s("type")}]"
            }
        }
        else -> ""
    }

    private fun result(m: JsonObject): List<EngineEvent> {
        val subtype = m.s("subtype")
        val failed = m.b("is_error") || (subtype != null && subtype != "success")
        val text = m.s("result") ?: (m["errors"] as? JsonArray)?.joinToString("\n") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val error = if (!failed) null else text?.ifBlank { null } ?: subtype ?: "The turn failed."
        return listOf(EngineEvent.TurnEnd(error, (m["duration_ms"] as? JsonPrimitive)?.doubleOrNull?.div(1000) ?: 0.0))
    }

    private fun control(m: JsonObject): Result {
        val id = m.s("request_id").orEmpty()
        val r = m.o("request")
        if (r.s("subtype") != "can_use_tool") {
            // Never leave the CLI waiting on something this app does not implement.
            return Result(
                emptyList(),
                buildJsonObject {
                    put("type", "control_response")
                    putJsonObject("response") {
                        put("subtype", "error")
                        put("request_id", id)
                        put("error", "unsupported: ${r.s("subtype")}")
                    }
                },
            )
        }
        val tool = r.s("tool_name").orEmpty()
        val input = r.o("input")
        val suggestions = r.a("permission_suggestions")
        pending[id] = Pending(input, suggestions)
        val questions = if (tool != "AskUserQuestion") emptyList() else input.a("questions").mapNotNull { q ->
            val o = q as? JsonObject ?: return@mapNotNull null
            Question(
                o.s("question").orEmpty(),
                o.s("header").orEmpty(),
                o.a("options").mapNotNull { c ->
                    (c as? JsonObject)?.let { Choice(it.s("label").orEmpty(), it.s("label").orEmpty(), it.s("description").orEmpty()) }
                },
                o.b("multiSelect"),
            )
        }
        return Result(
            listOf(
                EngineEvent.Ask(
                    id, tool, Describe.title(tool, input), Describe.detail(tool, input),
                    suggestions.isNotEmpty(), questions,
                ),
            ),
        )
    }

    private fun rateLimit(i: JsonObject): List<EngineEvent> =
        LimitsOf.claudeEvent(i).let { if (it.isEmpty()) emptyList() else listOf(EngineEvent.Usage(null, it)) } + limitReached(i)

    private fun limitReached(i: JsonObject): List<EngineEvent> = when (i.s("status")) {
        null, "allowed", "allowed_warning" -> emptyList()
        else -> {
            val at = (i["resetsAt"] as? JsonPrimitive)?.doubleOrNull
            val whenText = at?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date((it * 1000).toLong())) }
            listOf(EngineEvent.Notice("You have reached a usage limit" + (whenText?.let { ", which resets $it." } ?: ".")))
        }
    }
}

/** One-line titles and expandable details for tool calls. */
internal object Describe {
    fun title(tool: String, i: JsonObject): String = when (tool) {
        "Bash" -> i.s("description") ?: i.s("command").orEmpty().lineSequence().first()
        "Read" -> "Read ${i.s("file_path")}"
        "Edit" -> "Edit ${i.s("file_path")}"
        "Write" -> "Write ${i.s("file_path")}"
        "NotebookEdit" -> "Edit ${i.s("notebook_path")}"
        "Glob" -> "Find ${i.s("pattern")}" + (i.s("path")?.let { " in $it" } ?: "")
        "Grep" -> "Search for ${i.s("pattern")}" + (i.s("path")?.let { " in $it" } ?: "")
        "WebFetch" -> "Fetch ${i.s("url")}"
        "WebSearch" -> "Search the web: ${i.s("query")}"
        "Task", "Agent" -> "Subagent: ${i.s("description")}"
        "TodoWrite" -> "Update the to-do list"
        "AskUserQuestion" -> "Question"
        "ExitPlanMode" -> "Proposed plan"
        "Skill" -> "Skill ${i.s("skill") ?: ""}"
        "mcp__pocketbolt__suggest_command" -> "Suggest a command"
        "mcp__pocketbolt__read_run" -> "Read the output of ${i.s("id")}"
        "mcp__pocketbolt__list_runs" -> "List recent commands"
        "mcp__pocketbolt__phone_shell" -> i.s("why")?.ifBlank { null } ?: "Run a command on the phone"
        "mcp__pocketbolt__phone_screen" -> "Look at the screen"
        "mcp__pocketbolt__phone_touch" -> when (i.s("do")) {
            "open" -> "Open ${i.s("app").orEmpty()}"
            "settings" -> "Open the settings: ${i.s("page").orEmpty().replace('-', ' ')}"
            "tap" -> "Tap"
            "long_press" -> "Press and hold"
            "swipe" -> "Swipe"
            "type" -> "Type “${i.s("text").orEmpty().take(60)}”"
            "key" -> "Press ${i.s("key").orEmpty().replace('_', ' ')}"
            else -> if ("steps" in i) "Use the phone, ${i.a("steps").size} steps" else "Use the phone"
        } + (i.s("why")?.ifBlank { null }?.let { ": $it" } ?: "")
        else -> tool.removePrefix("mcp__").replace("__", ": ")
    }

    fun detail(tool: String, i: JsonObject): String = when (tool) {
        "Bash", "mcp__pocketbolt__phone_shell" -> i.s("command").orEmpty()
        "Edit" -> (i.s("old_string").orEmpty().lines().joinToString("\n") { "- $it" }) + "\n" +
            (i.s("new_string").orEmpty().lines().joinToString("\n") { "+ $it" })
        "Write" -> i.s("content").orEmpty()
        "Task", "Agent" -> i.s("prompt").orEmpty()
        "ExitPlanMode" -> i.s("plan").orEmpty()
        "TodoWrite" -> i.a("todos").joinToString("\n") { t ->
            val o = t as? JsonObject
            val mark = when (o?.s("status")) { "completed" -> "[x]"; "in_progress" -> "[~]"; else -> "[ ]" }
            "$mark ${o?.s("content")}"
        }
        "AskUserQuestion" -> ""
        else -> i.entries.joinToString("\n") { (k, v) ->
            "$k: " + if (v is JsonPrimitive) v.contentOrNull.orEmpty() else v.toString()
        }
    }
}

internal fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
internal fun JsonObject.o(k: String): JsonObject = this[k] as? JsonObject ?: EMPTY_OBJ
internal fun JsonObject.a(k: String): JsonArray = this[k] as? JsonArray ?: EMPTY_ARR
internal fun JsonObject.b(k: String): Boolean = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
internal fun JsonObject.i(k: String): Int = (this[k] as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0
private val EMPTY_OBJ = JsonObject(emptyMap())
private val EMPTY_ARR = buildJsonArray { }
