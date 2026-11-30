package app.pocketbolt.engine

import app.pocketbolt.guest.Cmd
import app.pocketbolt.guest.Guest
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * What the rest of the app knows about an agent CLI. Everything above this file
 * speaks only these types; everything CLI-specific lives in one [EngineSpec] and
 * one [Engine]. Adding an agent means adding those two and listing the spec in
 * [Engines].
 */
interface EngineSpec {
    val id: String
    val label: String
    val vendor: String

    /** Runs in the guest as `bash -c`. Must be idempotent: "Update" runs it again. */
    val installScript: String

    /** A guest path that exists once installed. */
    val binary: String

    /** Roughly, in MB, for the setup screen. */
    val downloadMb: Int

    /** Interactive sign-in, run on a pty. Opens its page with $BROWSER and may ask for a code on stdin. */
    val loginCommand: List<String>
    val logoutCommand: List<String>

    /** Sign-in by typing a code on the maker's page, which needs no page to find its way back here. Empty: none. */
    val codeLoginCommand: List<String> get() = emptyList()

    /** Where in the guest the CLI keeps its own logs, if it does: a folder, and what the file names start with. */
    val log: Pair<String, String>? get() = null

    /** What every process of this agent needs in its environment. */
    val env: Map<String, String> get() = emptyMap()

    /** The first is the default. By the user's choice that is the vendor's reviewed automatic mode, not a skip-all-checks one. */
    val modes: List<Choice>

    /** Blocking; may start the CLI. */
    fun signedIn(guest: Guest): Boolean

    fun create(guest: Guest, opts: LaunchOptions): Engine

    /** Asks a process of its own what is left of the plan. Blocking; costs no tokens. Null if it did not say. */
    fun limits(guest: Guest): Limits? = null

    fun installed(guest: Guest): Boolean = guest.installed && guest.host(binary).let {
        it.exists() || java.nio.file.Files.isSymbolicLink(it.toPath())
    }
}

data class Choice(val id: String, val label: String, val hint: String = "")

/**
 * The person's own choice, confirmed once per agent: every permission question is answered
 * "allow" by Pocketbolt ([app.pocketbolt.chat.Chat] does it), so that an agent can work while
 * nobody is looking. It is not a CLI's skip-all-checks flag: the CLI runs in its asking mode.
 */
const val FULL = "full"

internal val FULL_ACCESS = Choice(FULL, "Full access", "Never asks, so it can work while you are away. No reviewer, and no undo")

/** What a CLI that calls its asking mode [asking] is told for a Pocketbolt mode. */
internal fun native(mode: String, asking: String = "default") = if (mode == FULL) asking else mode

/** A slash command the agent itself understands: sent to it as the message text. */
@Serializable
data class SlashCommand(val name: String, val description: String = "", val hint: String = "")

/** [id] is what the CLI wants to be given; empty means its default. */
@Serializable
data class ModelInfo(val id: String, val label: String, val hint: String = "", val efforts: List<String> = emptyList())

data class LaunchOptions(
    /** Pocketbolt's chat id. Passed to the guest as POCKETBOLT_SESSION, so the bridge knows who is calling. */
    val session: String,
    /** The CLI's own conversation id from an earlier launch, to resume; null for a new one. */
    val resume: String?,
    val cwd: String,
    val model: String?,
    val effort: String?,
    val mode: String,
    /** Agent-neutral description of where it is running. */
    val briefing: String,
    /** Let the agent use the connectors of the person's account (mail, calendar, drive). */
    val connectors: Boolean,
)

/** A running agent process. One per open chat; started on the first message. */
interface Engine {
    val events: Flow<EngineEvent>

    /** What was said lately, for looking into a turn that does not seem to move. */
    val trace: Trace

    fun start()

    fun send(text: String)

    fun interrupt()

    fun setMode(mode: String)

    fun answer(id: String, answer: Answer)

    /** Asks what is left of the plan; the answer is an [EngineEvent.Usage]. False if this process cannot be asked. */
    fun askLimits(): Boolean = false

    fun close()
}

sealed interface Answer {
    data object Allow : Answer

    /** Allow, and stop asking for this kind of thing in this chat. */
    data object AllowSession : Answer
    data class Deny(val reason: String) : Answer
    data class Choices(val byQuestion: Map<String, String>) : Answer
}

data class Question(val text: String, val header: String, val options: List<Choice>, val multi: Boolean)

sealed interface EngineEvent {
    /** The process is up and answering, though no turn has started. */
    data object Up : EngineEvent
    data class Ready(val conversation: String, val model: String) : EngineEvent

    /** What is being waited for, when that is neither text nor a tool. */
    data class Status(val text: String) : EngineEvent
    data class Commands(val list: List<SlashCommand>) : EngineEvent
    data class Models(val list: List<ModelInfo>) : EngineEvent

    /** What is left of the plan: everything, or ([whole] is null) [some] of it. */
    data class Usage(val whole: Limits?, val some: List<Limit> = emptyList()) : EngineEvent

    /** Streaming text. [key] identifies the block; the same key may receive [TextDone] with the authoritative text. */
    data class TextDelta(val key: String, val text: String, val thinking: Boolean) : EngineEvent
    data class TextDone(val key: String, val text: String, val thinking: Boolean) : EngineEvent

    data class ToolStart(val id: String, val name: String, val title: String, val detail: String) : EngineEvent
    data class ToolEnd(val id: String, val output: String, val error: Boolean) : EngineEvent

    /** All the output so far of a tool that is still running. */
    data class ToolOutput(val id: String, val output: String) : EngineEvent

    data class Ask(
        val id: String,
        val tool: String,
        val title: String,
        val detail: String,
        val canAllowSession: Boolean,
        val questions: List<Question> = emptyList(),
    ) : EngineEvent

    /** The agent withdrew a pending [Ask]. */
    data class AskGone(val id: String) : EngineEvent

    data class Notice(val text: String) : EngineEvent

    /** The conversation that was to be resumed is gone. */
    data object Lost : EngineEvent
    data class NeedsSignIn(val text: String) : EngineEvent
    data class TurnEnd(val error: String?, val seconds: Double) : EngineEvent
    data class Exited(val code: Int, val stderr: String) : EngineEvent
}

/** Runs a short guest command to completion and returns (exit code, merged output). Blocking. */
fun Guest.capture(argv: List<String>, env: Map<String, String> = emptyMap()): Pair<Int, String> = capture(linux(argv, env = env))

fun capture(cmd: Cmd): Pair<Int, String> {
    val pb = ProcessBuilder(cmd.argv).directory(java.io.File(cmd.cwd)).redirectErrorStream(true)
    pb.environment().clear()
    pb.environment().putAll(cmd.env)
    val p = pb.start()
    p.outputStream.close()
    val out = p.inputStream.bufferedReader().readText()
    return p.waitFor() to out
}

object Engines {
    /** See docs/ADDING-AN-AGENT.md. Debug builds can swap in a demo (src/debug). */
    var all: List<EngineSpec> = listOf(ClaudeSpec, CodexSpec, AntigravitySpec)
        internal set

    operator fun get(id: String): EngineSpec = all.firstOrNull { it.id == id } ?: all.first()
}

/** The tools an install script needs, installed once. */
internal fun needs(vararg tools: Pair<String, String>): String = buildString {
    append("set -e\nneed=\"\"\n")
    for ((cmd, pkg) in tools) append("command -v $cmd >/dev/null || need=\"\$need $pkg\"\n")
    append("[ -e /etc/ssl/certs/ca-certificates.crt ] || need=\"\$need ca-certificates\"\n")
    append("if [ -n \"\$need\" ]; then\n  echo \"Installing:\$need\"\n  dpkg --configure -a\n")
    append("  apt-get update -q -o DPkg::Lock::Timeout=180\n")
    append("  apt-get install -y -q -f -o DPkg::Lock::Timeout=180 \$need\nfi\n")
}
