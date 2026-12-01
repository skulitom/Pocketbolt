package app.pocketbolt

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketbolt.bridge.AndroidShell
import app.pocketbolt.bridge.Bridge
import app.pocketbolt.bridge.BridgeHost
import app.pocketbolt.bridge.Mcp
import app.pocketbolt.bridge.Phone
import app.pocketbolt.bridge.Reply
import app.pocketbolt.chat.Chat
import app.pocketbolt.chat.ChatFile
import app.pocketbolt.chat.ChatMeta
import app.pocketbolt.chat.Item
import app.pocketbolt.control.Control
import app.pocketbolt.control.Keep
import app.pocketbolt.control.PhoneTools
import app.pocketbolt.control.Watch
import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.Engines
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.PROBE
import app.pocketbolt.engine.s
import app.pocketbolt.guest.Guest
import app.pocketbolt.guest.Rootfs
import app.pocketbolt.runs.Report
import app.pocketbolt.runs.Run
import app.pocketbolt.runs.RunState
import app.pocketbolt.runs.Runs
import app.pocketbolt.runs.Target
import app.pocketbolt.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.UUID

class App : Application() {
    lateinit var state: AppState
        private set

    override fun onCreate() {
        super.onCreate()
        state = AppState(this)
    }
}

val Context.appState: AppState get() = (applicationContext as App).state

/** Everything that outlives a screen. */
class AppState(val app: Application) : BridgeHost {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val guest = Guest(app)
    val runs = Runs(guest, scope)
    val phone = Phone(app, guest)
    val updater = Updater(this)
    val usage = Usage(this)
    val watch = Watch(app, scope) { Notify.control(app, it.takeIf { !phone.onScreen }) }
    private val bridge = Bridge(guest, scope, this)
    private val phoneTools = PhoneTools(this)
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "kind" }
    private val chatsDir = File(app.filesDir, "chats").apply { mkdirs() }

    val chats = mutableStateListOf<Chat>()
    var current by mutableStateOf<Chat?>(null)

    // ---- settings --------------------------------------------------------

    var autoReport by mutableStateOf(prefs.getBoolean("autoReport", true))
        private set

    fun putAutoReport(v: Boolean) {
        autoReport = v
        prefs.edit().putBoolean("autoReport", v).apply()
    }

    /** The agent new chats start with. */
    var engineId by mutableStateOf(prefs.getString("engine", Engines.all.first().id)!!)
        private set

    fun chooseEngine(id: String) {
        engineId = id
        prefs.edit().putString("engine", id).apply()
    }

    /** Off unless asked for: an agent that reads arbitrary files should not also hold the person's mail. */
    var connectors by mutableStateOf(prefs.getBoolean("connectors", false))
        private set

    fun putConnectors(v: Boolean) {
        connectors = v
        prefs.edit().putBoolean("connectors", v).apply()
        chats.filter { !it.busy }.forEach { it.sleep() }
    }

    // ---- setup -----------------------------------------------------------

    var linuxReady by mutableStateOf(guest.installed)
        private set
    var setupStep by mutableStateOf("")
        private set
    var setupFraction by mutableStateOf(0f)
        private set
    var setupError by mutableStateOf<String?>(null)
        private set
    val agents: List<Agent> = Engines.all.map { Agent(it, this) }

    fun agent(id: String): Agent = agents.firstOrNull { it.spec.id == id } ?: agents.first()

    val anyReady get() = agents.any { it.ready }

    init {
        guest.prepare()
        runs.load()
        loadChats()
        bridge.start()
        // Whether they are signed in is only looked into when somebody opens the app: it starts each CLI.
        agents.forEach { it.look() }
        updater.start()
        usage.start()
        Control.changed = watch::changed
        watch.begin(everAsked = chats.any { c -> c.items.any { it is Item.Ask && it.tool == Chat.PHONE } })
        scope.launch { Control.keep(withContext(Dispatchers.IO) { Keep.valid(app) }) }
        scope.launch {
            runs.ended.collect { r ->
                agents.firstOrNull { it.installRun == r.id }?.onInstallEnded()
                val chat = chats.firstOrNull { it.meta.id == r.session } ?: return@collect
                val report = withContext(Dispatchers.IO) { Report.forChat(runs, r) }
                chat.onRunEnded(r, report)
            }
        }
        scope.launch {
            // Keep the process alive, and the CPU on, exactly while something is working.
            while (true) {
                val w = when {
                    runs.running || setupStep.isNotEmpty() -> KeepAlive.Work.COMMAND
                    chats.any { it.busy && !it.waitsForPerson } -> KeepAlive.Work.AGENT
                    chats.any { it.busy } || agents.any { it.login.running } -> KeepAlive.Work.WAITING
                    else -> KeepAlive.Work.NONE
                }
                KeepAlive.set(app, w, whatIsHappening(w))
                delay(1500)
            }
        }
    }

    /** For the notification that shows while something runs. */
    private fun whatIsHappening(w: KeepAlive.Work): KeepAlive.Now {
        val busy = chats.filter { it.busy }
        val c = busy.singleOrNull()
        return when {
            c != null -> {
                val name = agent(c.meta.engine).spec.label
                KeepAlive.Now(
                    if (c.waitsForPerson) "$name is waiting for you" else if (Control.free) "$name is working, and may control the phone" else "$name is working",
                    listOf(usage.brief(c), c.step.ifEmpty { c.meta.title }).filter { it.isNotEmpty() }.joinToString(" · "), c.meta.id, c.since,
                )
            }
            busy.size > 1 -> KeepAlive.Now("${busy.size} agents are " + if (busy.all { it.waitsForPerson }) "waiting for you" else "working", busy.joinToString(", ") { it.meta.title })
            setupStep.isNotEmpty() -> KeepAlive.Now("Setting up Linux", setupStep)
            w == KeepAlive.Work.WAITING -> KeepAlive.Now("Waiting for you to sign in")
            else -> KeepAlive.Now("A command is running", runs.all.value.values.lastOrNull { !it.over && it.started > 0 }?.command?.lineSequence()?.first().orEmpty())
        }
    }

    /** The person is looking at this chat. */
    fun looksAt(c: Chat) = phone.onScreen && current === c

    private fun turnEnded(c: Chat, error: String?) {
        usage.onTurnEnd(c)
        if (looksAt(c)) return
        c.markUnread()
        if (!phone.onScreen && notifyDone) Notify.finished(app, c, agent(c.meta.engine).spec.label, error)
    }

    /** Files picked or shared, on their way into a message. */
    fun attach(c: Chat, uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val got = withContext(Dispatchers.IO) { uris.map { Inbox.take(app, guest, it, c.meta.id) } }
            c.attachments += got.filterNotNull().filter { a -> c.attachments.none { it.path == a.path } }
            val bad = got.count { it == null }
            if (bad > 0) Toast.makeText(app, if (bad == 1) "One file could not be read." else "$bad files could not be read.", Toast.LENGTH_LONG).show()
        }
    }

    /** Something another app shared starts a chat of its own, and waits there to be sent. */
    fun receive(s: Inbox.Shared) {
        val c = newChat()
        if (s.text.isNotBlank()) c.draft = listOf(c.draft, s.text).filter { it.isNotBlank() }.joinToString("\n")
        attach(c, s.files)
    }

    /** Opens a chat, as from its notification. */
    fun openChat(id: String) {
        chats.firstOrNull { it.meta.id == id }?.let { current = it }
    }

    /** Called when the app comes to the screen, and when another chat is chosen. */
    fun seen() {
        current?.let { it.seen(); Notify.clear(app, it.meta.id) }
        usage.onScreen()
    }

    var notifyDone by mutableStateOf(prefs.getBoolean("notifyDone", true))
        private set

    fun putNotifyDone(v: Boolean) {
        notifyDone = v
        prefs.edit().putBoolean("notifyDone", v).apply()
    }

    /** Android leaves the app alone when it works with the screen off. */
    var background by mutableStateOf(false)
        private set
    var canNotify by mutableStateOf(false)
        private set

    /** Xiaomi's switch for apps that start by themselves. Null if that cannot be told. */
    var autostart by mutableStateOf<Boolean?>(null)
        private set

    fun refreshAccess() {
        if (Watch.xiaomi) autostart = try {
            Class.forName("android.miui.AppOpsUtils").getMethod("getApplicationAutoStart", Context::class.java, String::class.java).invoke(null, app, app.packageName) == 0
        } catch (_: Exception) {
            null
        }
        watch.look()
        background = app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName)
        canNotify = app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    }

    /** Full access has been explained and accepted, per agent. */
    fun fullAccepted(engine: String) = prefs.getBoolean("full.$engine", false)

    fun acceptFull(engine: String) = prefs.edit().putBoolean("full.$engine", true).apply()

    /** Re-reads what is installed and signed in. */
    fun refresh() {
        linuxReady = guest.installed
        agents.forEach { it.refresh() }
    }

    private var installJob: Job? = null

    fun installLinux() {
        if (installJob?.isActive == true) return
        setupError = null
        setupStep = "Starting"
        installJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    var last = 0L
                    Rootfs(guest, app.cacheDir).install { step, f ->
                        val now = System.currentTimeMillis()
                        if (now - last > 100 || f >= 1f) {
                            last = now
                            scope.launch { setupStep = step; setupFraction = f }
                        }
                    }
                }
            } catch (e: Exception) {
                setupError = e.message ?: e.toString()
            }
            setupStep = ""
            refresh()
        }
    }

    // ---- chats -----------------------------------------------------------

    private fun make(f: ChatFile) = Chat(
        f.meta, f.items, f.blockRuns, guest, runs, scope,
        briefing = { Briefing.text(guest, f.meta.id.let { id -> chats.firstOrNull { it.meta.id == id }?.meta?.mode } == FULL) },
        autoReport = { autoReport },
        onChange = ::saveSoon,
        connectors = { connectors },
        onNeedsSignIn = { c -> agent(c.meta.engine).markSignedIn(false) },
        onLearn = { c, e -> agent(c.meta.engine).learn(e) },
        onAsk = { c, a -> if (phone.onScreen) { if (!looksAt(c)) c.markUnread() } else if (!askThere(c, a)) Notify.ask(app, c, a) },
        onTurnEnd = ::turnEnded,
        onStop = ::stopControl,
    )

    private fun loadChats() {
        chatsDir.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull {
            try {
                json.decodeFromString<ChatFile>(it.readText())
            } catch (_: Exception) {
                null
            }
        }.sortedByDescending { it.meta.updated }.forEach { f ->
            // Whatever was pending when the process died cannot be answered any more.
            val items = f.items.map { i ->
                when {
                    i is Item.Tool && !i.done -> i.copy(done = true)
                    i is Item.Ask && i.answer.isEmpty() -> i.copy(answer = "Not answered")
                    else -> i
                }
            }
            // Auto became the default after these were made: move them over, once.
            val meta = if (prefs.getBoolean("autoByDefault", false)) f.meta else f.meta.copy(mode = Engines[f.meta.engine].modes.first().id)
            val cut = if (!meta.running) items
            else items + Item.Note("Pocketbolt was closed while ${Engines[meta.engine].label} was working.", resume = true)
            chats += make(f.copy(meta = meta.copy(running = false), items = cut))
        }
        prefs.edit().putBoolean("autoByDefault", true).apply()
        current = chats.firstOrNull()
    }

    fun newChat(engine: String = engineId): Chat {
        chooseEngine(engine)
        // An untouched chat is as good as a new one.
        chats.firstOrNull { it.items.isEmpty() && it.meta.engine == engineId }?.let { current = it; return it }
        val c = make(
            ChatFile(
                ChatMeta(
                    UUID.randomUUID().toString(), engineId,
                    model = prefs.getString("model.$engineId", "")!!,
                    effort = prefs.getString("effort.$engineId", "")!!,
                    mode = prefs.getString("mode2.$engineId", Engines[engineId].modes.first().id)!!,
                    cwd = if (guest.hasStorageAccess()) "/sdcard" else "/root",
                ),
                emptyList(),
            ),
        )
        chats.add(0, c)
        current = c
        return c
    }

    fun usualModel(engine: String) = prefs.getString("model.$engine", "")!!

    /** New chats start the way the last one was set up. */
    fun rememberChoices(c: Chat) = prefs.edit()
        .putString("model.${c.meta.engine}", c.meta.model)
        .putString("effort.${c.meta.engine}", c.meta.effort)
        .putString("mode2.${c.meta.engine}", c.meta.mode)
        .apply()

    /** Just deleted: its file stays until the person can no longer change their mind. */
    var deleted by mutableStateOf<Chat?>(null)
        private set
    private var forget: Job? = null

    fun deleteChat(c: Chat) {
        reallyDelete()
        c.sleep()
        chats -= c
        if (current === c) current = chats.firstOrNull()
        deleted = c
        forget = scope.launch { delay(6000); reallyDelete() }
    }

    fun undoDelete() {
        forget?.cancel()
        deleted?.let { chats.add(it); chats.sortByDescending { x -> x.meta.updated }; current = it }
        deleted = null
    }

    private fun reallyDelete() {
        forget?.cancel()
        val c = deleted ?: return
        deleted = null
        saves.remove(c.meta.id)?.cancel()
        File(chatsDir, "${c.meta.id}.json").delete()
        scope.launch(Dispatchers.IO) { Inbox.forget(guest, c.meta.id) }
    }

    private val saves = HashMap<String, Job>()

    private fun saveSoon(c: Chat) {
        if (saves[c.meta.id]?.isActive == true) return
        saves[c.meta.id] = scope.launch {
            delay(400)
            val f = c.file()
            withContext(Dispatchers.IO) {
                val to = File(chatsDir, "${f.meta.id}.json")
                val tmp = File(to.path + ".tmp")
                tmp.writeText(json.encodeToString(ChatFile.serializer(), f))
                tmp.renameTo(to)
            }
        }
    }

    // ---- bridge ----------------------------------------------------------

    override suspend fun tool(session: String, name: String, args: JsonObject): Reply = when (name) {
        "suggest_command" -> suggest(session, args)
        "phone_shell" -> phoneTools.shell(session, args)
        "phone_touch" -> phoneTools.touch(session, args)
        "phone_screen" -> phoneTools.screen(session, args)
        "list_runs" -> {
            val n = Mcp.intArg(args, "limit", 15).coerceIn(1, 100)
            val rows = runs.all.value.values.sortedByDescending { it.created }.take(n)
            Reply(if (rows.isEmpty()) "No commands yet." else rows.joinToString("\n") { Report.line(it) })
        }
        "read_run" -> {
            val r = runs[args.s("id").orEmpty()]
            if (r == null) Reply("No run with that id.", error = true)
            else withContext(Dispatchers.IO) {
                val offset = if ("offset" in args) Mcp.intArg(args, "offset", 0) else null
                Reply(Report.forTool(runs, r, offset, Mcp.intArg(args, "limit", 200).coerceIn(1, 2000)))
            }
        }
        else -> Reply("No such tool.", error = true)
    }

    private suspend fun suggest(session: String, args: JsonObject): Reply {
        val command = args.s("command").orEmpty()
        if (command.isBlank()) return Reply("command is empty", error = true)
        val target = if (args.s("target") == "android") Target.ANDROID else Target.LINUX
        val wait = Mcp.intArg(args, "wait_seconds", 600).coerceIn(1, 3300)
        val (chat, run, left) = withContext(Dispatchers.Main) {
            val c = chats.firstOrNull { it.meta.id == session } ?: return@withContext null
            val cwd = args.s("cwd") ?: if (target == Target.LINUX) c.meta.cwd else "/sdcard"
            val r = runs.propose(command, target, cwd, args.s("why").orEmpty(), session, byAgent = true)
            val left = c.offer(r)
            if (!phone.onScreen) Notify.run(app, c, r) else if (!looksAt(c)) c.markUnread()
            Triple(c, r, left)
        } ?: return Reply("That chat no longer exists.", error = true)

        val decided = coroutineScope {
            val decision = async { runs.await(run.id) { it.state != RunState.PROPOSED } }
            select<Run?> {
                decision.onAwait { it }
                left.onAwait { null }
            }.also { decision.cancel() }
        } ?: return Reply(
            "The user has not decided: they wrote a message instead, or stopped. The command stays on offer with its Run button, " +
                "and you will be told if they run it. Answer them first; do not offer it again unless it has to change or they ask.",
        )
        if (decided.state == RunState.DISMISSED) {
            withContext(Dispatchers.Main) { chat.handedOver(run.id) }
            return Reply("The user did not run it.")
        }
        val done: Run? = withTimeoutOrNull(wait * 1000L) { runs.await(run.id) { it.over } }
        withContext(Dispatchers.Main) { if (done != null) chat.handedOver(run.id) else chat.stoppedWaiting(run.id) }
        val text = withContext(Dispatchers.IO) { Report.forTool(runs, runs[run.id] ?: decided, null, 200) }
        val note = if (done == null) "\nStill running. You will be told when it ends; read_run shows more meanwhile." else ""
        return Reply(text + note)
    }

    /** Set by the activity: goes out of the way of the app that was there before. */
    var leave: (() -> Unit)? = null

    /** A question about the phone is asked where the person is looking, over the app it is about. */
    private fun askThere(c: Chat, a: Item.Ask): Boolean {
        val h = Control.hands
        if (a.tool != Chat.PHONE || h == null || h.locked || !app.getSystemService(PowerManager::class.java).isInteractive) return false
        h.overlay.ask(
            "Let ${agent(c.meta.engine).spec.label} do this?", a.detail, a.title,
            listOfNotNull(
                "Allow" to { c.answer(a, Answer.Allow, "Allowed") },
                if (!a.canAllowSession) null else if (c.meta.mode == FULL) "Stop asking" to { c.answer(a, Answer.AllowSession, "Allowed, with what follows in chats with full access") }
                else "For 30 min" to { c.answer(a, Answer.AllowSession, "Allowed, with what follows for 30 minutes") },
                "Deny" to { c.answer(a, Answer.Deny("The user declined this."), "Denied") },
            ),
        )
        return true
    }

    /** Stop means stop: nothing of the agent's goes on touching the phone, and it has to ask again. */
    private fun stopControl(c: Chat) {
        if (phoneTools.stop(c.meta.id)) Control.kill()
        if (c.busy) Control.askAgain()
        Control.hands?.overlay?.hide()
    }

    override suspend fun call(session: String, argv: List<String>): Pair<Int, String> {
        if (session == PROBE) return 1 to "Not from here."
        // The sign-in console is the one caller trusted to open a page without asking.
        if (argv[0] in listOf("open-url", "xdg-open") && agents.any { it.login.owns(session) }) return phone.browse(argv.getOrElse(1) { "" })
        if (argv[0] == "android") return AndroidShell(guest).run(argv.drop(1))
        return phone.run(argv)
    }
}
