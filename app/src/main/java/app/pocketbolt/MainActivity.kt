package app.pocketbolt

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketbolt.ui.ChatScreen
import app.pocketbolt.ui.ChatsDrawer
import app.pocketbolt.ui.CommandsScreen
import app.pocketbolt.ui.PocketboltTheme
import app.pocketbolt.ui.SettingsScreen
import app.pocketbolt.ui.SetupScreen
import kotlinx.coroutines.launch

enum class Screen { CHAT, COMMANDS, SETTINGS, SETUP }

class MainActivity : ComponentActivity() {
    private val state get() = appState
    private var storage by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PocketboltTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Root(state, storage) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        storage = state.guest.hasStorageAccess()
        state.phone.onScreen = true
        state.refresh()
        state.updater.refresh()
    }

    override fun onPause() {
        state.phone.onScreen = false
        state.updater.leftScreen()
        super.onPause()
    }
}

@Composable
private fun Root(state: AppState, storage: Boolean) {
    var screen by rememberSaveable { mutableStateOf(if (state.agents.any { it.installed }) Screen.CHAT else Screen.SETUP) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    BackHandler(screen != Screen.CHAT && state.linuxReady) { screen = Screen.CHAT }
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = screen == Screen.CHAT,
        drawerContent = {
            ModalDrawerSheet {
                ChatsDrawer(
                    state,
                    onPick = { scope.launch { drawer.close() } },
                    onNew = { state.newChat(it.spec.id); scope.launch { drawer.close() } },
                )
            }
        },
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (screen) {
                        Screen.CHAT -> state.current?.meta?.title?.ifEmpty { null } ?: "Pocketbolt"
                        Screen.COMMANDS -> "Commands"
                        Screen.SETTINGS -> "Settings"
                        Screen.SETUP -> "Setup"
                    },
                    Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (screen == Screen.CHAT) TextButton({ scope.launch { drawer.open() } }) { Text("Chats") }
                else TextButton({ screen = Screen.CHAT }) { Text("Chat") }
                if (screen != Screen.COMMANDS) TextButton({ screen = Screen.COMMANDS }) { Text("Commands") }
                if (screen != Screen.SETTINGS) TextButton({ screen = Screen.SETTINGS }) { Text("Settings") }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (screen) {
                    Screen.SETUP -> SetupScreen(state, storage) { screen = if (state.anyReady) Screen.CHAT else Screen.COMMANDS }
                    Screen.COMMANDS -> CommandsScreen(state)
                    Screen.SETTINGS -> SettingsScreen(state, storage, onSetup = { screen = Screen.SETUP })
                    Screen.CHAT -> {
                        // Chats are shown while sign-in is still being checked: they can be read either way.
                        val usable = state.agents.any { it.installed && it.signedIn != false }
                        if (!usable) {
                            Column(Modifier.padding(24.dp)) {
                                Text("Install an agent and sign in to start chatting.", style = MaterialTheme.typography.bodyLarge)
                                TextButton({ screen = Screen.SETUP }) { Text("Open setup") }
                            }
                        } else {
                            val chat = state.current ?: state.newChat(
                                (state.agents.firstOrNull { it.spec.id == state.engineId && it.installed } ?: state.agents.first { it.installed }).spec.id,
                            )
                            ChatScreen(state, chat, go = { screen = it }, openChats = { scope.launch { drawer.open() } })
                        }
                    }
                }
            }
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
