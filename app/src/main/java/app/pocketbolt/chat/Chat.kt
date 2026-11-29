package app.pocketbolt.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.Choice
import app.pocketbolt.engine.Engine
import app.pocketbolt.engine.EngineEvent
import app.pocketbolt.engine.Engines
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.LaunchOptions
import app.pocketbolt.engine.Question
import app.pocketbolt.engine.Trace
import app.pocketbolt.guest.Guest
import app.pocketbolt.runs.Run
import app.pocketbolt.runs.RunState
import app.pocketbolt.runs.Runs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface Item {
    @Serializable
    @SerialName("user")
    data class User(val text: String, val files: List<Attachment> = emptyList()) : Item

    /** [key] stays stable while the text streams in, and identifies the code blocks inside it. */
    @Serializable
    @SerialName("text")
    data class Text(val key: String, val text: String, val thinking: Boolean = false) : Item

    @Serializable
    @SerialName("tool")
    data class Tool(
        val id: String,
        val name: String,
        val title: String,
        val detail: String = "",
        val output: String = "",
        val done: Boolean = false,
        val error: Boolean = false,
    ) : Item

    @Serializable
    @SerialName("ask")
    data class Ask(
        val id: String,
        val tool: String,
        val title: String,
        val detail: String,
        val canAllowSession: Boolean,
        val questions: List<Q> = emptyList(),
        /** Empty while it waits for the person. */
        val answer: String = "",
    ) : Item

    @Serializable
    @SerialName("run")
    data class RunCard(val run: String) : Item

    @Serializable
    @SerialName("note")
    data class Note(val text: String, val error: Boolean = false, /** Offer to carry on. */ val resume: Boolean = false) : Item
}

/** A file handed to the agent. [path] is where it sees it. */
@Serializable
data class Attachment(val path: String, val name: String, val image: Boolean = false)

@Serializable
data class Q(val text: String, val header: String, val options: List<Pair<String, String>>, val multi: Boolean)

@Serializable
data class ChatMeta(
    val id: String,
    val engine: String,
    val title: String = "",
    /** The CLI's own id for this conversation. */
    val conversation: String? = null,
    val model: String = "",
    val effort: String = "",
    val mode: String = "default",
    val cwd: String = "/root",
    val created: Long = System.currentTimeMillis(),
    val updated: Long = System.currentTimeMillis(),
    /** A turn is running. Still true after a restart means it was cut off. */
    val running: Boolean = false,
    /** Something happened that the person has not seen. */
    val unread: Boolean = false,
)

@Serializable
data class ChatFile(val meta: ChatMeta, val items: List<Item>, val blockRuns: Map<String, String> = emptyMap())

/** One conversation. Lives on the main thread; the engine's threads only ever reach it through [onEvent]. */
class Chat(
    meta: ChatMeta,
    items: List<Item>,
    blockRuns: Map<String, String>,
    private val guest: Guest,
    private val runs: Runs,
    private val scope: CoroutineScope,
    private val briefing: () -> String,
    private val autoReport: () -> Boolean,
    private val onChange: (Chat) -> Unit,
    private val connectors: () -> Boolean,
    private val onNeedsSignIn: (Chat) -> Unit,
    private val onLearn: (Chat, EngineEvent) -> Unit,
    private val onAsk: (Chat, Item.Ask) -> Unit,
    private val onTurnEnd: (Chat, String?) -> Unit,
) {
    var meta by mutableStateOf(meta)
        private set
    val items = mutableStateListOf<Item>().apply { addAll(items) }

    /** "<text key>#<code block index>" -> run id. */
    val blockRuns = mutableStateMapOf<String, String>().apply { putAll(blockRuns) }
    var busy by mutableStateOf(false)
        private set
    var model by mutableStateOf("")
        private set

    /** The process has answered; until then the chat says "Starting". */
    var up by mutableStateOf(false)
        private set

    private var engine: Engine? = null
    private var feed: Job? = null
    private var idle: Job? = null

    /** Runs whose result an MCP call is waiting for, and those it has already been given. */
    private val waiting = HashSet<String>()

    /** Nothing can move until the person presses a button on a card. */
    val waitsForPerson: Boolean
        get() = waiting.any { runs[it]?.state == RunState.PROPOSED } || items.takeLast(40).any { it is Item.Ask && it.answer.isEmpty() }
    private val delivered = HashSet<String>()

    /** Results the agent has not heard about yet. */
    private val unreported = ArrayList<String>()

    val alive get() = engine != null

    /** What is being written but has not been sent. */
    var draft by mutableStateOf("")
    val attachments = mutableStateListOf<Attachment>()

    /** When the current turn began. */
    var since = 0L
        private set

    /** What the agent waits for when it is neither thinking, writing nor running something. */
    var phase by mutableStateOf("")
        private set

    /** Kept after the process is gone, so that its end can still be looked into. */
    var trace: Trace? = null
        private set

    /** What the agent is doing, in a few words. */
    val step: String
        get() = (items.lastOrNull { it !is Item.User } as? Item.Tool)?.takeIf { !it.done }?.title.orEmpty()

    /** The last thing the agent said, for a list or a notification. */
    val lastWords: String
        get() = (items.lastOrNull { (it is Item.Text && !it.thinking) || it is Item.Note } ?: return "").let { if (it is Item.Text) it.text else (it as Item.Note).text }

    fun seen() {
        if (meta.unread) {
            meta = meta.copy(unread = false)
            onChange(this)
        }
    }

    fun markUnread() {
        meta = meta.copy(unread = true)
        onChange(this)
    }

    fun send(text: String, files: List<Attachment> = emptyList()) {
        // Talking instead of pressing Run is an answer too: let a waiting suggest_command return.
        for (id in waiting.toList()) runs.dismiss(id)
        for (a in items.filterIsInstance<Item.Ask>().filter { it.answer.isEmpty() }) {
            answer(a, Answer.Deny("The user replied instead: $text"), "Replied instead")
        }
        items += Item.User(text, files)
        if (meta.title.isEmpty()) meta = meta.copy(title = text.lineSequence().first().ifBlank { files.firstOrNull()?.name.orEmpty() }.take(60))
        deliver(withFiles(text, files))
    }

    /** After the app was closed mid-turn. */
    fun resume(note: Item.Note) {
        val at = items.indexOf(note)
        if (at >= 0) items[at] = note.copy(resume = false)
        send("Continue where you left off.")
    }

    private fun deliver(text: String) {
        val news = unreported.joinToString("\n\n")
        unreported.clear()
        if (!busy) since = System.currentTimeMillis()
        busy = true
        meta = meta.copy(running = true, unread = false)
        idle?.cancel()
        val full = if (news.isEmpty()) text else if (text.isEmpty()) news else "$news\n\n$text"
        try {
            ensure().send(full)
        } catch (e: Exception) {
            busy = false
            items += Item.Note(e.message ?: "The agent could not be started.", error = true)
        }
        changed()
    }

    private fun ensure(): Engine {
        engine?.let { return it }
        val e = Engines[meta.engine].create(
            guest,
            LaunchOptions(meta.id, meta.conversation, meta.cwd, meta.model, meta.effort, meta.mode, briefing(), connectors()),
        )
        engine = e
        trace = e.trace
        phase = "Starting " + Engines[meta.engine].label
        // Subscribed before start(): the flow replays nothing.
        feed = scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) { e.events.collect { if (engine === e) onEvent(it) } }
        e.start()
        return e
    }

    private fun onEvent(e: EngineEvent) {
        // Some agents go on by themselves after a turn, when a task in the background ends.
        if (!busy && idle?.isActive == true) sleepLater()
        when (e) {
            is EngineEvent.Up -> up = true
            is EngineEvent.Status -> {
                phase = e.text
                return
            }
            is EngineEvent.Commands, is EngineEvent.Models -> {
                onLearn(this, e)
                return
            }
            is EngineEvent.Ready -> {
                model = e.model
                if (e.conversation.isNotEmpty()) meta = meta.copy(conversation = e.conversation)
            }
            is EngineEvent.TextDelta -> {
                val at = textIndex(e.key)
                if (at < 0) items += Item.Text(e.key, e.text, e.thinking)
                else (items[at] as Item.Text).let { items[at] = it.copy(text = it.text + e.text) }
                return // saved when the block completes
            }
            is EngineEvent.TextDone -> {
                val at = textIndex(e.key)
                if (at < 0) items += Item.Text(e.key, e.text, e.thinking) else items[at] = (items[at] as Item.Text).copy(text = e.text)
            }
            is EngineEvent.ToolStart -> if (e.name != "mcp__pocketbolt__suggest_command" && e.name != "AskUserQuestion") {
                items += Item.Tool(e.id, e.name, e.title, e.detail.take(MAX_KEPT))
            }
            is EngineEvent.ToolOutput -> {
                val at = items.indexOfLast { it is Item.Tool && it.id == e.id }
                if (at >= 0) items[at] = (items[at] as Item.Tool).copy(output = e.output.takeLast(MAX_KEPT))
                return // saved when the tool ends
            }
            is EngineEvent.ToolEnd -> {
                phase = "Waiting for the model"
                val at = items.indexOfLast { it is Item.Tool && it.id == e.id }
                if (at >= 0) items[at] = (items[at] as Item.Tool).copy(output = e.output.take(MAX_KEPT), done = true, error = e.error)
            }
            is EngineEvent.Ask -> if (meta.mode == FULL && allowable(e.tool, e.questions.isEmpty())) engine?.answer(e.id, Answer.Allow) else {
                val ask = Item.Ask(
                    e.id, e.tool, e.title, e.detail.take(MAX_KEPT) + (if (e.detail.length > MAX_KEPT) "\n[${e.detail.length - MAX_KEPT} more characters are not shown]" else ""), e.canAllowSession, e.questions.map(::toQ),
                )
                items += ask
                onAsk(this, ask)
            }
            is EngineEvent.AskGone -> {
                val at = items.indexOfLast { it is Item.Ask && it.id == e.id && it.answer.isEmpty() }
                if (at >= 0) items[at] = (items[at] as Item.Ask).copy(answer = "Withdrawn")
            }
            is EngineEvent.Notice -> if ((items.lastOrNull() as? Item.Note)?.text != e.text) items += Item.Note(e.text)
            is EngineEvent.NeedsSignIn -> {
                items += Item.Note(e.text.ifBlank { "Sign in to continue." }, error = true)
                onNeedsSignIn(this)
            }
            is EngineEvent.TurnEnd -> {
                busy = false
                meta = meta.copy(running = false)
                closeOpenTools()
                val shown = (items.lastOrNull { it !is Item.User } as? Item.Note)?.text
                if (e.error != null && e.error != shown) items += Item.Note(e.error, error = true)
                // A command that finished mid-turn, outside suggest_command.
                if (unreported.isNotEmpty() && autoReport()) deliver("") else {
                    sleepLater()
                    onTurnEnd(this, e.error)
                }
            }
            is EngineEvent.Exited -> {
                val unexpected = busy
                engine = null
                up = false
                feed?.cancel()
                feed = null
                waiting.clear()
                busy = false
                meta = meta.copy(running = false)
                closeOpenTools()
                if (unexpected) {
                    val why = e.stderr.trim().lines().takeLast(12).joinToString("\n")
                    val said = "${Engines[meta.engine].label} stopped (exit ${e.code})."
                    items += Item.Note(said + if (why.isEmpty()) "" else "\n$why", error = true, resume = true)
                    onTurnEnd(this, said)
                }
            }
        }
        changed()
    }

    private fun textIndex(key: String) = items.indexOfLast { it is Item.Text && it.key == key }

    private fun closeOpenTools() {
        for (i in items.indices) {
            val t = items[i]
            if (t is Item.Tool && !t.done) items[i] = t.copy(done = true)
            if (t is Item.Ask && t.answer.isEmpty()) items[i] = t.copy(answer = "Not answered")
        }
    }

    /** A question only the person can answer stays theirs, whatever the mode: a choice, or a go-ahead for a plan. */
    private fun allowable(tool: String, plain: Boolean) = plain && tool != "AskUserQuestion" && tool != "ExitPlanMode"

    private fun toQ(q: Question) = Q(q.text, q.header, q.options.map { it.label to it.hint }, q.multi)

    fun answer(ask: Item.Ask, a: Answer, label: String) {
        val at = items.indexOfLast { it is Item.Ask && it.id == ask.id }
        if (at < 0 || (items[at] as Item.Ask).answer.isNotEmpty()) return
        items[at] = ask.copy(answer = label)
        engine?.answer(ask.id, a)
        changed()
    }

    /** Asks the agent to stop. One that does not react within seconds is ended: Stop has to mean stop. */
    fun interrupt() {
        for (id in waiting.toList()) runs.dismiss(id)
        val e = engine ?: return
        e.interrupt()
        scope.launch(Dispatchers.Main) {
            delay(STOP_MS)
            if (engine === e && busy) {
                trace?.add(Trace.Kind.NOTE, "It did not react to Stop within ${STOP_MS / 1000} s and was ended.")
                sleep()
                items += Item.Note("Stopped. ${Engines[meta.engine].label} did not react, so it was closed. The conversation is kept.")
                changed()
            }
        }
    }

    /** Ends a process that seems stuck, starts a new one, and picks the work up again. */
    fun restart() {
        val last = items.indexOfLast { it is Item.User }
        val user = items.getOrNull(last) as? Item.User ?: return
        val nothingYet = items.drop(last + 1).none { it is Item.Tool || it is Item.Text || it is Item.RunCard || it is Item.Ask }
        sleep()
        items += Item.Note("${Engines[meta.engine].label} was restarted.")
        // It may never have got the message; if it did something with it, it carries on from there.
        deliver(if (nothingYet) withFiles(user.text, user.files) else "Continue where you left off.")
    }

    private fun withFiles(text: String, files: List<Attachment>) =
        if (files.isEmpty()) text else text + "\n\nAttached files:\n" + files.joinToString("\n") { "- " + it.path }

    fun setMode(c: Choice) {
        meta = meta.copy(mode = c.id)
        engine?.setMode(c.id)
        if (c.id == FULL) items.filterIsInstance<Item.Ask>().filter { it.answer.isEmpty() && allowable(it.tool, it.questions.isEmpty()) }.forEach { answer(it, Answer.Allow, "Allowed") }
        changed()
    }

    /** Applies from the next message: the process is restarted and the conversation resumed. */
    fun setModel(model: String, effort: String) {
        if (meta.model == model && meta.effort == effort) return
        meta = meta.copy(model = model, effort = effort)
        if (!busy) sleep()
        changed()
    }

    /** Ends the process, keeping the conversation; the next message resumes it. */
    fun sleep() {
        val e = engine ?: return
        engine = null
        up = false
        feed?.cancel()
        feed = null
        waiting.clear()
        e.close()
        if (busy) {
            busy = false
            meta = meta.copy(running = false)
            closeOpenTools()
        }
    }

    private fun sleepLater() {
        // An idle agent holds a few hundred MB. Give it back.
        idle?.cancel()
        idle = scope.launch(Dispatchers.Main) {
            delay(IDLE_MS)
            if (!busy && waiting.isEmpty()) sleep()
        }
    }

    // ---- commands --------------------------------------------------------

    /** Run pressed on a code block in the agent's text. */
    fun runBlock(key: String, command: String, target: app.pocketbolt.runs.Target) {
        val r = runs.propose(
            command, target,
            cwd = if (target == app.pocketbolt.runs.Target.LINUX) meta.cwd else "/sdcard",
            session = meta.id, byAgent = true,
        )
        blockRuns[key] = r.id
        runs.start(r.id)
        changed()
    }

    /** From the suggest_command tool. */
    fun offer(run: Run) {
        waiting += run.id
        items += Item.RunCard(run.id)
        changed()
    }

    fun handedOver(id: String) {
        delivered += id
        waiting -= id
    }

    /** The tool stopped waiting while the command still runs; its end will be reported like any other. */
    fun stoppedWaiting(id: String) {
        waiting -= id
    }

    fun onRunEnded(r: Run, report: String) {
        if (r.session != meta.id || r.state == RunState.DISMISSED) return
        if ((r.id in waiting && alive) || r.id in delivered) return
        delivered += r.id
        unreported += report
        if (!busy && autoReport()) deliver("")
    }

    private fun changed() {
        meta = meta.copy(updated = System.currentTimeMillis())
        onChange(this)
    }

    fun rename(title: String) {
        meta = meta.copy(title = title)
        changed()
    }

    fun file() = ChatFile(meta, items.toList(), blockRuns.toMap())

    private companion object {
        const val MAX_KEPT = 20_000
        const val IDLE_MS = 4 * 60_000L
        const val STOP_MS = 7_000L
    }
}
