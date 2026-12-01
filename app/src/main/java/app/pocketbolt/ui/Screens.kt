package app.pocketbolt.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.pocketbolt.Agent
import app.pocketbolt.AppState
import app.pocketbolt.BuildConfig
import app.pocketbolt.control.Control
import app.pocketbolt.control.Watch
import app.pocketbolt.runs.RunState
import app.pocketbolt.runs.Target
import kotlinx.coroutines.launch

/** The steps, each showing its own state. Also serves as the "Setup" part of Settings. */
@Composable
fun SetupScreen(state: AppState, storage: Boolean, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { state.refreshAccess() }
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

        Step(5, "Work in the background", state.background && state.canNotify, "Lets agents finish while you use other apps or the screen is off, and tell you when they are done or need you.") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.background) SmallButton("Allow background work", filled = true) { ctx.startActivity(unrestricted(ctx.packageName)) }
                if (!state.canNotify) SmallButton("Allow notifications", filled = state.background) {
                    if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) else ctx.startActivity(notifications(ctx.packageName))
                }
            }
        }

        var how by remember { mutableStateOf(false) }
        if (how && Control.hands == null) HowToTurnOn(state.watch.lost) { how = false }
        Step(6, "Phone control", Control.hands != null, "Lets agents change Android's settings, manage apps, see the screen and use other apps for you. Turned on here on the phone, once.") {
            SmallButton("Turn on phone control", filled = true) { how = true }
        }

        if (state.anyReady) SmallButton("Start", filled = true, onClick = onDone)
        else if (state.linuxReady) TextButton(onDone) { Text("Use the command line for now") }
    }
}

private fun unrestricted(pkg: String) =
    @Suppress("BatteryLife") Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))

private fun notifications(pkg: String) = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)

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
        if (shown.isEmpty()) {
            Column(Modifier.weight(1f).fillMaxWidth().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Text("Commands you run here, and the ones agents suggest, stay here with their output.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { items(shown, key = { it.id }) { RunCard(it.id) } }
        }
        val box = RoundedCornerShape(24.dp)
        Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp).fillMaxWidth().clip(box).background(c.surfaceContainerHigh).border(1.dp, c.outlineVariant, box)) {
            Box(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 4.dp)) {
                if (text.isEmpty()) Text("Type a command", style = Mono, color = c.onSurfaceVariant)
                BasicTextField(
                    text, { text = it }, Modifier.fillMaxWidth().heightIn(max = 140.dp),
                    textStyle = Mono.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
            }
            Row(Modifier.padding(start = 14.dp, end = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(target == Target.LINUX, { target = Target.LINUX }, { Text("Ubuntu") })
                FilterChip(target == Target.ANDROID, { target = Target.ANDROID }, { Text("Android") })
                Box(Modifier.weight(1f))
                FilledIconButton(
                    {
                        val cwd = if (state.guest.hasStorageAccess()) "/sdcard" else "/root"
                        state.runs.start(state.runs.propose(text, target, cwd).id)
                        text = ""
                    },
                    Modifier.size(44.dp), enabled = text.isNotBlank() && (target == Target.ANDROID || state.linuxReady),
                ) { Icon(Icons.play, "Run", Modifier.size(20.dp)) }
            }
        }
    }
}

@Composable
fun SettingsScreen(state: AppState, storage: Boolean, onSetup: () -> Unit, onUsage: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by state.runs.all.collectAsState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { state.refreshAccess() }
    fun open(i: Intent) = ctx.startActivity(i)
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Section("Agents") {
            for (a in state.agents) {
                AgentSetting(a, onSetup)
                a.installRun?.let { all[it] }?.let { Box(Modifier.padding(12.dp)) { RunCard(it.id, showCommand = false) } }
            }
            Setting("Usage left", "The limits of your plans, and where to show them") { SmallButton("Open", onClick = onUsage) }
        }
        PhoneControl(state)
        Section("This phone") {
            Setting("All files access", if (storage) "On: agents can read and change shared storage" else "Off: agents only see this app's own files", good = storage) {
                SmallButton(if (storage) "Change" else "Allow") { open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
            }
            Setting("Background work", if (state.background) "On: agents keep going when you leave the app" else "Off: Android may stop them when you leave the app", good = state.background) {
                if (state.background) SmallButton("App info") { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
                else SmallButton("Allow", filled = true) { open(unrestricted(ctx.packageName)) }
            }
            if (Watch.xiaomi) Setting(
                "Autostart",
                when (state.autostart) {
                    true -> "On: the phone lets Pocketbolt start by itself, so phone control comes back after updates and restarts"
                    false -> "Off: the phone may keep Pocketbolt and phone control from coming back after updates and restarts"
                    null -> "Allow it, so that phone control comes back after updates and restarts"
                },
                good = state.autostart != false,
            ) { SmallButton(if (state.autostart == true) "Change" else "Allow", filled = state.autostart == false) { autostart(ctx) } }
            Setting("Notifications", if (state.canNotify) "On" else "Off: you will not hear when an agent is done or needs you", good = state.canNotify) {
                if (state.canNotify) SmallButton("Change") { open(notifications(ctx.packageName)) }
                else SmallButton("Allow", filled = true) { if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else open(notifications(ctx.packageName)) }
            }
        }
        Section("Chats") {
            Toggle("Tell me when an agent is done", "With a notification, when you are in another app", state.notifyDone, state::putNotifyDone)
            Toggle("Send results to the agent", "When a command you ran from a chat ends", state.autoReport, state::putAutoReport)
            Toggle("Account connectors", "Such as Gmail, Drive and Calendar. They cost a lot of context, and put your mail within reach of an agent that reads files here", state.connectors, state::putConnectors)
        }
        val up = state.updater
        var confirm by remember { mutableStateOf("") }
        if (confirm.isNotEmpty()) AlertDialog(
            { confirm = "" },
            title = { Text("Stop and update?") },
            text = { Text("Still running: $confirm. Updating stops it. Chats are kept, and can be continued afterwards.") },
            confirmButton = { TextButton({ confirm = ""; scope.launch { up.updateNow() } }) { Text("Stop and update") } },
            dismissButton = { TextButton({ confirm = "" }) { Text("Not now") } },
        )
        Section("Pocketbolt ${BuildConfig.VERSION_NAME}") {
            Setting("Updates", up.status.ifEmpty { "From github.com/${BuildConfig.REPO}" }) {
                if (up.ready != null && up.allowed) SmallButton("Update now", filled = true) { if (up.inTheWay.isEmpty()) scope.launch { up.updateNow() } else confirm = up.inTheWay }
                else if (!up.allowed) SmallButton("Allow") { open(unknownApps(ctx.packageName)) }
                else SmallButton("Check") { scope.launch { up.check() } }
            }
            Toggle("Update by itself", "A few times a day, also on mobile data, when nothing is running", up.auto, up::putAuto)
            Setting("Command history", "The logs of finished commands") { SmallButton("Clear") { state.runs.clearHistory() } }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onSetup) { Text("Setup") }
            TextButton({ open(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.REPO}"))) }) { Text("Source") }
            TextButton({ open(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.REPO}/blob/main/THIRD-PARTY.md"))) }) { Text("Licences") }
        }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column {
        Text(title, Modifier.padding(start = 4.dp, top = 10.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = c.primary)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surfaceContainerLow)) { content() }
    }
}

@Composable
internal fun Setting(title: String, text: String, good: Boolean = true, control: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = if (good) c.onSurfaceVariant else c.secondary)
        }
        control()
    }
}

/** The whole row is the switch. */
@Composable
internal fun Toggle(title: String, text: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null)
    }
}

@Composable
private fun AgentSetting(a: Agent, onSetup: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    Setting(a.spec.label, agentNote(a) + leftOf(a), good = a.ready || a.signedIn == null) {
        if (!a.ready) SmallButton("Set up", filled = true, onClick = onSetup)
        else {
            SmallButton("Update") { a.install() }
            Box {
                IconBtn(Icons.more, "More for ${a.spec.label}", MaterialTheme.colorScheme.onSurfaceVariant, 20) { menu = true }
                DropdownMenu(menu, { menu = false }) { DropdownMenuItem({ Text("Sign out") }, { menu = false; leaving = true }) }
            }
        }
    }
    if (leaving) AlertDialog(
        { leaving = false },
        title = { Text("Sign out of ${a.spec.label}?") },
        text = { Text("Your chats stay. You need to sign in again to continue them.") },
        confirmButton = { TextButton({ leaving = false; a.signOut() }) { Text("Sign out") } },
        dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } },
    )
}
