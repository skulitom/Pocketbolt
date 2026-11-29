package app.pocketbolt

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketbolt.engine.EngineEvent
import app.pocketbolt.engine.EngineSpec
import app.pocketbolt.engine.LaunchOptions
import app.pocketbolt.engine.ModelInfo
import app.pocketbolt.engine.SlashCommand
import app.pocketbolt.engine.capture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One agent's standing on this phone: installed, signed in, and what it last said it can do. */
class Agent(val spec: EngineSpec, private val state: AppState) {
    @Serializable
    private data class Catalog(val commands: List<SlashCommand> = emptyList(), val models: List<ModelInfo> = emptyList())

    private val file = File(state.app.filesDir, "catalog-${spec.id}.json")
    private val json = Json { ignoreUnknownKeys = true }

    var installed by mutableStateOf(false)
        private set

    /** null: not known yet. */
    var signedIn by mutableStateOf<Boolean?>(null)
        private set
    var installRun by mutableStateOf<String?>(null)
        private set
    var commands by mutableStateOf<List<SlashCommand>>(emptyList())
        private set
    var models by mutableStateOf(listOf(ModelInfo("", "Default")))
        private set
    val login = Login(this, state)
    val ready get() = installed && signedIn == true

    private var checking: Job? = null
    private var probe: Job? = null

    init {
        try {
            val c = json.decodeFromString<Catalog>(file.readText())
            commands = c.commands
            if (c.models.isNotEmpty()) models = c.models
        } catch (_: Exception) {
            // Never asked yet.
        }
    }

    /** Sign-in is only checked while unknown or absent: it costs a CLI start. */
    fun refresh() {
        installed = spec.installed(state.guest)
        if (!installed || signedIn == true || checking?.isActive == true || login.running) return
        checking = state.scope.launch {
            signedIn = check()
            if (signedIn == true && (commands.isEmpty() || models.size <= 1)) fetchCatalog()
        }
    }

    suspend fun check(): Boolean = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(90_000) { spec.signedIn(state.guest) } ?: false
        } catch (_: Exception) {
            false
        }
    }

    fun markSignedIn(yes: Boolean) {
        signedIn = yes
        if (yes) fetchCatalog()
    }

    /** Install and update are the same script. Runs as an ordinary command, so its log is kept and visible. */
    fun install() {
        val r = state.runs.propose(spec.installScript, why = (if (installed) "Update " else "Install ") + spec.label)
        installRun = r.id
        state.runs.start(r.id)
    }

    fun onInstallEnded() {
        refresh()
        if (signedIn == true) fetchCatalog()
    }

    fun signOut() {
        state.scope.launch {
            state.chats.filter { it.meta.engine == spec.id }.forEach { it.sleep() }
            withContext(Dispatchers.IO) {
                try {
                    state.guest.capture(spec.logoutCommand, spec.env)
                } catch (_: Exception) {
                }
            }
            signedIn = check()
        }
    }

    /** What a running chat's process reported. */
    fun learn(e: EngineEvent) {
        when (e) {
            is EngineEvent.Commands -> if (e.list.isNotEmpty()) commands = e.list.filter { !it.name.startsWith("__") }.distinctBy { it.name }.sortedBy { it.name }
            is EngineEvent.Models -> if (e.list.isNotEmpty()) models = e.list
            else -> return
        }
        val c = Catalog(commands, models)
        state.scope.launch(Dispatchers.IO) {
            try {
                file.writeText(json.encodeToString(Catalog.serializer(), c))
            } catch (_: Exception) {
            }
        }
    }

    /** Starts the CLI just for its handshake, so that names and commands are there before the first message. No tokens are used. */
    fun fetchCatalog() {
        if (probe?.isActive == true || state.chats.any { it.meta.engine == spec.id && it.alive }) return
        probe = state.scope.launch {
            val e = spec.create(
                state.guest,
                LaunchOptions("catalog", null, "/root", null, null, spec.modes.first().id, "", connectors = false),
            )
            var gotModels = false
            var gotCommands = false
            val feed = launch(start = CoroutineStart.UNDISPATCHED) {
                e.events.collect {
                    learn(it)
                    if (it is EngineEvent.Models) gotModels = true
                    if (it is EngineEvent.Commands) gotCommands = true
                }
            }
            try {
                withContext(Dispatchers.IO) { e.start() }
                withTimeoutOrNull(30_000) { while (!gotModels || !gotCommands) delay(200) }
            } catch (_: Exception) {
            }
            feed.cancel()
            e.close()
        }
    }
}
