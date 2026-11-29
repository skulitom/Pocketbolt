package app.pocketbolt.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.pocketbolt.Agent
import app.pocketbolt.AppState
import app.pocketbolt.BuildConfig
import app.pocketbolt.runs.RunState
import app.pocketbolt.runs.Target
import kotlinx.coroutines.launch

/** The steps, each showing its own state. Also serves as the "Setup" part of Settings. */
@Composable
fun SetupScreen(state: AppState, storage: Boolean, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Mascot(if (state.setupStep.isNotEmpty()) Mood.WORK else Mood.IDLE, 2f)
            Text("Set up Pocketbolt", style = MaterialTheme.typography.headlineSmall)
        }

        Step(1, "Linux", state.linuxReady, "Downloads Ubuntu ${app.pocketbolt.guest.Rootfs.VERSION} (28 MB) into this app's private storage.") {
            if (state.setupStep.isNotEmpty()) {
                Text(state.setupStep, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator({ state.setupFraction }, Modifier.fillMaxWidth())
            } else {
                state.setupError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                SmallButton(if (state.setupError == null) "Install Linux" else "Try again", filled = true) {
                    if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                    state.installLinux()
                }
            }
        }

        Step(2, "Agents", state.anyReady && state.agents.all { it.ready }, "Install the ones you have a subscription for. Each signs in with its own maker, and keeps its credentials in this app's private storage.", enabled = state.linuxReady) {
            for (a in state.agents) AgentCard(state, a)
        }

        Step(3, "Your files", storage, "Lets agents see this phone's shared storage: photos, downloads, documents. You can turn it off again at any time.") {
            SmallButton("Allow access to files", filled = true) {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }
        }

        Step(4, "Updates", state.updater.allowed, "Lets Pocketbolt install new versions of itself from its GitHub releases. Only files signed with the same key are accepted.") {
            SmallButton("Allow updates", filled = true) { ctx.startActivity(unknownApps(ctx.packageName)) }
        }

        if (state.anyReady) SmallButton("Start", filled = true, onClick = onDone)
        else if (state.linuxReady) TextButton(onDone) { Text("Use the command line for now") }
    }
}

private fun unknownApps(pkg: String) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$pkg"))

/** One agent: install, sign in, or that it is ready. */
@Composable
private fun AgentCard(state: AppState, a: Agent) {
    val all by state.runs.all.collectAsState()
    val c = MaterialTheme.colorScheme
    CardBox {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(a.spec.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(agentNote(a), style = MaterialTheme.typography.bodySmall, color = if (a.ready) c.primary else c.onSurfaceVariant)
            }
            val r = a.installRun?.let { all[it] }
            if (!a.installed) {
                if (r != null) RunCard(r.id, showCommand = false)
                if (r == null || r.over) {
                    Text("Downloads about ${a.spec.downloadMb} MB from ${a.spec.vendor}.", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    SmallButton(if (r == null) "Install" else "Try again", filled = true) { a.install() }
                }
            } else {
                if (r != null && !r.over) RunCard(r.id, showCommand = false)
                if (a.signedIn == false) SignIn(a)
            }
        }
    }
}

@Composable
private fun SignIn(a: Agent) {
    val ctx = LocalContext.current
    val login = a.login
    if (!login.running) {
        if (login.output.isNotEmpty()) Output(login.output.takeLast(1500), 160)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("Sign in with ${a.spec.vendor}", filled = true) { login.start() }
            if (a.spec.codeLoginCommand.isNotEmpty()) SmallButton("Use a code") { login.start(byCode = true) }
        }
        return
    }
    val code = login.code
    if (code != null) {
        Text("Open the page and type this code:", style = MaterialTheme.typography.bodyMedium)
        Text(code, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
    } else {
        Text("Your browser opens by itself. If it does not, use the button. If the page gives you a code, paste it here.", style = MaterialTheme.typography.bodyMedium)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (code != null) SmallButton("Copy code") { copy(ctx, code) }
        login.url?.let { u -> SmallButton("Open sign-in page") { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } }
        SmallButton("Cancel") { login.cancel() }
    }
    if (code == null) InputRow("Paste the code") { login.submit(it) }
    // What the CLI itself says, so that a failure is visible rather than a spinner that never ends.
    Output(login.output.lines().filter { "https://" !in it }.joinToString("\n").trim().takeLast(800), 120)
}

@Composable
private fun Step(n: Int, title: String, done: Boolean, text: String, enabled: Boolean = true, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (done) "✓" else "$n", style = MaterialTheme.typography.titleMedium, color = if (done) c.primary else c.onSurfaceVariant)
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled || done) c.onSurface else c.onSurfaceVariant)
        }
        if (!done) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            if (enabled) content()
        }
    }
}

/** Run any command yourself. Agents can see these too, through list_runs and read_run. */
@Composable
fun CommandsScreen(state: AppState, modifier: Modifier = Modifier) {
    val all by state.runs.all.collectAsState()
    var text by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf(Target.LINUX) }
    val c = MaterialTheme.colorScheme
    val shown = all.values.filter { it.state != RunState.DISMISSED }.sortedByDescending { it.created }.take(60)
    Column(modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), reverseLayout = true,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { items(shown, key = { it.id }) { RunCard(it.id) } }
        Column(Modifier.fillMaxWidth().background(c.surfaceContainerLow).padding(12.dp)) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).padding(horizontal = 4.dp, vertical = 8.dp)) {
                if (text.isEmpty()) Text("Type a command", style = Mono, color = c.onSurfaceVariant)
                BasicTextField(
                    text, { text = it }, Modifier.fillMaxWidth().heightIn(max = 140.dp),
                    textStyle = Mono.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(target == Target.LINUX, { target = Target.LINUX }, { Text("Ubuntu") })
                FilterChip(target == Target.ANDROID, { target = Target.ANDROID }, { Text("Android") })
                Box(Modifier.weight(1f))
                SmallButton("Run", filled = true, enabled = text.isNotBlank() && (target == Target.ANDROID || state.linuxReady)) {
                    val cwd = if (state.guest.hasStorageAccess()) "/sdcard" else "/root"
                    state.runs.start(state.runs.propose(text, target, cwd).id)
                    text = ""
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(state: AppState, storage: Boolean, onSetup: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var signingOut by remember { mutableStateOf("") }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Setting("Send results to the agent", "When a command you ran from a chat ends, tell the agent straight away.") {
            Switch(state.autoReport, state::putAutoReport)
        }
        Setting("All files access", if (storage) "On: agents can read and change this phone's shared storage." else "Off: agents only see this app's own files.") {
            SmallButton("Change") {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }
        }
        Setting("Account connectors", "Let agents use the connectors of your account, such as Gmail, Drive and Calendar. They cost a lot of context, and put your mail within reach of an agent that reads files on this phone.") {
            Switch(state.connectors, state::putConnectors)
        }
        for (a in state.agents) {
            Setting(a.spec.label, agentNote(a) + if (a.installed) ". Updates only when you press Update." else ".") {
                when {
                    !a.ready -> SmallButton("Set up", onClick = onSetup)
                    signingOut == a.spec.id -> SmallButton("Really sign out") { signingOut = ""; a.signOut() }
                    else -> {
                        TextButton({ signingOut = a.spec.id }) { Text("Sign out") }
                        SmallButton("Update") { a.install() }
                    }
                }
            }
            val all by state.runs.all.collectAsState()
            a.installRun?.let { all[it] }?.let { RunCard(it.id, showCommand = false) }
        }
        val up = state.updater
        val scope = rememberCoroutineScope()
        Setting("Pocketbolt ${BuildConfig.VERSION_NAME}", up.status.ifEmpty { "New versions come from github.com/${BuildConfig.REPO}." }) {
            if (up.ready != null && up.allowed) SmallButton("Update now", filled = true) { scope.launch { up.install(asked = true) } }
            else if (!up.allowed) SmallButton("Allow") { ctx.startActivity(unknownApps(ctx.packageName)) }
            else SmallButton("Check") { scope.launch { up.check() } }
        }
        Setting("Automatic updates", "Looks for a new version a few times a day, also on mobile data, and installs it when nothing is running.") {
            Switch(up.auto, up::putAuto)
        }
        Setting("Background limits", "Android may stop long jobs. Setting Pocketbolt's battery use to \"No restrictions\" helps.") {
            SmallButton("App info") {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
            }
        }
        Setting("Command history", "Deletes the logs of finished commands.") { SmallButton("Clear") { state.runs.clearHistory() } }
        Row {
            TextButton(onSetup) { Text("Show setup") }
            TextButton({ ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.REPO}/blob/main/THIRD-PARTY.md"))) }) { Text("Licences") }
        }
    }
}

@Composable
private fun Setting(title: String, text: String, control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        control()
    }
}

@Composable
fun ChatsDrawer(state: AppState, onPick: () -> Unit, onNew: (Agent) -> Unit) {
    val c = MaterialTheme.colorScheme
    var deleting by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val ready = state.agents.filter { it.ready }
        Text("New chat", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in ready.ifEmpty { state.agents.take(1) }) SmallButton(a.spec.label, filled = a.spec.id == state.engineId) { onNew(a) }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(state.chats, key = { it.meta.id }) { chat ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (state.current === chat) c.surfaceContainerHigh else c.surfaceContainerLow)
                        .clickable { state.current = chat; onPick() }.padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(chat.meta.title.ifEmpty { "New chat" }, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                        Text(state.agent(chat.meta.engine).spec.label, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    }
                    if (deleting == chat.meta.id) TextButton({ deleting = null; state.deleteChat(chat) }) { Text("Delete?", color = c.error) }
                    else TextButton({ deleting = chat.meta.id }) { Text("×", color = c.onSurfaceVariant) }
                }
            }
        }
    }
}
