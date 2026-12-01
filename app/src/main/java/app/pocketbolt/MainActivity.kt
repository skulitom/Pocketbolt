package app.pocketbolt

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketbolt.chat.Chat
import app.pocketbolt.chat.Item
import app.pocketbolt.control.Control
import app.pocketbolt.ui.ActivityView
import app.pocketbolt.ui.ChatScreen
import app.pocketbolt.ui.ChatsDrawer
import app.pocketbolt.ui.CommandsScreen
import app.pocketbolt.ui.ControlNotice
import app.pocketbolt.ui.IconBtn
import app.pocketbolt.ui.Icons
import app.pocketbolt.ui.Mascot
import app.pocketbolt.ui.ModelSheet
import app.pocketbolt.ui.Mood
import app.pocketbolt.ui.PocketboltTheme
import app.pocketbolt.ui.RenameDialog
import app.pocketbolt.ui.SettingsScreen
import app.pocketbolt.ui.SetupScreen
import app.pocketbolt.ui.SmallButton
import app.pocketbolt.ui.UsageScreen
import app.pocketbolt.ui.UsageTag
import app.pocketbolt.ui.shareText
import kotlinx.coroutines.launch

enum class Screen { CHAT, COMMANDS, SETTINGS, SETUP, USAGE }

class MainActivity : ComponentActivity() {
    private val state get() = appState
    private var storage by mutableStateOf(false)
    private var screen by mutableStateOf<Screen?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light icons on the bars: the app is dark whatever the phone is set to.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        state.leave = { moveTaskToBack(true) }
        screen = savedInstanceState?.getString("screen")?.let { s -> Screen.entries.firstOrNull { it.name == s } }
        // Once only: not again on a rotation, nor when the app is brought back from the list of recent apps.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
        // Said, not left open: the first agent to be installed would otherwise end the setup of the others.
        if (screen == null && state.agents.none { it.installed }) screen = Screen.SETUP
        setContent {
            PocketboltTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Root(state, storage, screen ?: if (state.agents.any { it.installed }) Screen.CHAT else Screen.SETUP) { screen = it }
                }
            }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        screen?.let { out.putString("screen", it.name) }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        take(i)
    }

    /** A chat to open, from a notification, or something another app shared. */
    private fun take(i: Intent) {
        val shared = Inbox.read(i)
        if (shared != null) {
            if (state.agents.none { it.installed }) return
            screen = Screen.CHAT
            state.receive(shared)
        } else if (i.data?.scheme == "pocketbolt" && i.data?.schemeSpecificPart == Notify.USAGE) {
            screen = Screen.USAGE
        } else if (i.data?.scheme == "pocketbolt" && i.data?.schemeSpecificPart == Notify.SETTINGS) {
            screen = Screen.SETTINGS
        } else if (i.data?.scheme == "pocketbolt") {
            state.openChat(i.data!!.schemeSpecificPart)
            screen = Screen.CHAT
        }
    }

    /**
     * While agents can inject touches and keys, injected ones do not work Pocketbolt itself: an agent
     * that taps its way through the phone must not get to press its own Allow. Android gives whatever
     * is injected this device id, whatever it claims to be. Back, and what a keyboard app types, pass.
     */
    private fun injected(device: Int) = Control.injected(device)

    override fun dispatchTouchEvent(e: MotionEvent): Boolean = injected(e.deviceId) || super.dispatchTouchEvent(e)

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean = injected(e.deviceId) || super.dispatchGenericMotionEvent(e)

    override fun dispatchKeyEvent(e: KeyEvent): Boolean =
        (injected(e.deviceId) && e.keyCode != KeyEvent.KEYCODE_BACK && e.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0) || super.dispatchKeyEvent(e)

    override fun onResume() {
        super.onResume()
        storage = state.guest.hasStorageAccess()
        state.phone.onScreen = true
        state.refresh()
        state.updater.refresh()
        state.refreshAccess()
        state.seen()
    }

    override fun onPause() {
        state.phone.onScreen = false
        state.updater.leftScreen()
        super.onPause()
    }
}

@Composable
private fun Root(state: AppState, storage: Boolean, screen: Screen, go: (Screen) -> Unit) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val keyboard = LocalSoftwareKeyboardController.current
    val openChats = { keyboard?.hide(); scope.launch { drawer.open() }; Unit }

    BackHandler(screen != Screen.CHAT && (state.linuxReady || state.agents.any { it.installed })) { go(Screen.CHAT) }
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    LaunchedEffect(state.current, screen) { if (state.phone.onScreen && screen == Screen.CHAT) state.seen() }
    val gone = state.deleted
    LaunchedEffect(gone) {
        if (gone == null) snack.currentSnackbarData?.dismiss()
        else if (snack.showSnackbar("Chat deleted", "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) state.undoDelete()
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = screen == Screen.CHAT || drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                ChatsDrawer(state, onPick = { go(Screen.CHAT); scope.launch { drawer.close() } }, go = go)
            }
        },
    ) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.fillMaxSize().widthIn(max = 760.dp)) {
                // Chats are shown while sign-in is still being checked: they can be read either way.
                val usable = state.agents.any { it.installed && it.signedIn != false }
                val chat = if (screen == Screen.CHAT && usable) state.current ?: state.newChat(
                    (state.agents.firstOrNull { it.spec.id == state.engineId && it.installed } ?: state.agents.first { it.installed }).spec.id,
                ) else null
                if (chat != null) ChatBar(state, chat, go, openChats)
                else Bar(
                    when (screen) { Screen.CHAT -> "Pocketbolt"; Screen.COMMANDS -> "Commands"; Screen.SETTINGS -> "Settings"; Screen.SETUP -> "Setup"; Screen.USAGE -> "Usage left" },
                    onBack = if (screen != Screen.CHAT && (state.linuxReady || usable)) ({ go(Screen.CHAT) }) else null, openChats,
                )
                if (chat != null) ControlNotice(state)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        screen == Screen.SETUP -> SetupScreen(state, storage) { go(if (state.anyReady) Screen.CHAT else Screen.COMMANDS) }
                        screen == Screen.COMMANDS -> CommandsScreen(state)
                        screen == Screen.SETTINGS -> SettingsScreen(state, storage, onSetup = { go(Screen.SETUP) }, onUsage = { go(Screen.USAGE) })
                        screen == Screen.USAGE -> UsageScreen(state, onSetup = { go(Screen.SETUP) })
                        chat != null -> ChatScreen(state, chat, go, openChats)
                        else -> Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                            Mascot(Mood.IDLE, 3f)
                            Spacer(Modifier.height(16.dp))
                            Text("Install an agent and sign in to start chatting.", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(16.dp))
                            SmallButton("Open setup", filled = true) { go(Screen.SETUP) }
                        }
                    }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp))
        }
    }

    state.phone.confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { state.phone.answer(false) },
            title = { Text(c.title) },
            text = { Text(c.text) },
            confirmButton = { TextButton({ state.phone.answer(true) }) { Text("Yes") } },
            dismissButton = { TextButton({ state.phone.answer(false) }) { Text("No") } },
        )
    }
}

@Composable
private fun Bar(title: String, onBack: (() -> Unit)?, openChats: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconBtn(Icons.back, "Back", onClick = onBack) else IconBtn(Icons.menu, "Chats", onClick = openChats)
        Text(title, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ChatBar(state: AppState, chat: Chat, go: (Screen) -> Unit, openChats: () -> Unit) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var activity by remember { mutableStateOf(false) }
    val agent = state.agent(chat.meta.engine)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            IconBtn(Icons.menu, "Chats", onClick = openChats)
            // Something in another chat wants to be looked at.
            val others = state.chats.any { it !== chat && (it.meta.unread || (it.busy && it.waitsForPerson)) }
            if (others) Box(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp).size(9.dp).clip(CircleShape).background(c.secondary))
        }
        Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { choosing = true }.padding(horizontal = 6.dp, vertical = 6.dp)) {
            Text(chat.meta.title.ifEmpty { "New chat" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    agent.spec.label + if (agent.signedIn == false) " · not signed in" else "",
                    style = MaterialTheme.typography.bodySmall, color = if (agent.signedIn == false) c.error else c.onSurfaceVariant, maxLines = 1,
                )
                if (agent.signedIn != false) UsageTag(state.usage.tightest(chat))
            }
        }
        IconBtn(Icons.plus, "New chat") { state.newChat(chat.meta.engine) }
        Box {
            IconBtn(Icons.more, "More") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                @Composable
                fun entry(label: String, icon: ImageVector, action: () -> Unit) =
                    DropdownMenuItem({ Text(label) }, { menu = false; action() }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })
                if (chat.items.isNotEmpty()) {
                    entry("Rename", Icons.edit) { renaming = true }
                    entry("Share chat", Icons.share) { shareText(ctx, transcript(chat)) }
                }
                if (chat.trace != null) entry("Activity", Icons.bolt) { activity = true }
                if (agent.signedIn == false) entry("Sign in", Icons.next) { go(Screen.SETUP) }
                entry("Usage left", Icons.gauge) { go(Screen.USAGE) }
                entry("Commands", Icons.terminal) { go(Screen.COMMANDS) }
                entry("Settings", Icons.settings) { go(Screen.SETTINGS) }
                if (chat.items.isNotEmpty()) entry("Delete chat", Icons.trash) { state.deleteChat(chat) }
            }
        }
    }
    if (activity) ActivityView(state, chat) { activity = false }
    if (renaming) RenameDialog(chat) { renaming = false }
    if (choosing) ModelSheet(state, chat, go) { choosing = false }
}

/** The conversation as plain text: what was said, without the steps in between. */
internal fun transcript(chat: Chat): String = chat.items.mapNotNull {
    when (it) {
        is Item.User -> "> " + it.text.replace("\n", "\n> ")
        is Item.Text -> it.text.trim().takeIf { _ -> !it.thinking }
        is Item.Note -> "(${it.text})"
        else -> null
    }
}.joinToString("\n\n")
