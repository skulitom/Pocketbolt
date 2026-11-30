package app.pocketbolt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketbolt.Agent
import app.pocketbolt.AppState
import app.pocketbolt.Screen
import app.pocketbolt.chat.Chat
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.SlashCommand
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Commands the app answers itself. They win over an agent's command of the same name. */
internal val APP_COMMANDS = listOf(
    SlashCommand("new", "Start a new chat"),
    SlashCommand("clear", "Start a new chat"),
    SlashCommand("chats", "Switch to another chat"),
    SlashCommand("agent", "Choose the agent", "[name]"),
    SlashCommand("model", "Choose the model", "[name]"),
    SlashCommand("effort", "Choose how hard it thinks", "[level]"),
    SlashCommand("mode", "Choose how much it does on its own"),
    SlashCommand("usage", "See what is left of your plans"),
    SlashCommand("commands", "Run a command yourself"),
    SlashCommand("rename", "Rename this chat", "[title]"),
    SlashCommand("stop", "Stop the current turn"),
    SlashCommand("login", "Sign in to an agent"),
    SlashCommand("settings", "Open settings"),
)

internal object Complete {
    /** The command being typed: "/co" -> "co". null once arguments have begun, or when this is not a command. */
    fun slash(text: String): String? =
        if (text.startsWith("/") && text.none { it == ' ' || it == '\n' } && text.drop(1).none { it == '/' }) text.drop(1) else null

    /** Best first: whole-name prefix, then a prefix of any part ("review" finds "code-review"), then anywhere. */
    fun rank(list: List<SlashCommand>, typed: String): List<SlashCommand> {
        val q = typed.lowercase()
        if (q.isEmpty()) return list
        return list.mapNotNull { c ->
            val n = c.name.lowercase()
            val score = when {
                n == q -> 0
                n.startsWith(q) -> 1
                n.split('-', '_', ':').any { it.startsWith(q) } -> 2
                q in n -> 3
                else -> return@mapNotNull null
            }
            score to c
        }.sortedBy { it.first }.map { it.second }
    }

    /** The path being typed after "@" at the end of the text: "look in @Down" -> "Down". */
    fun at(text: String): String? {
        val start = text.lastIndexOf('@')
        if (start < 0 || (start > 0 && !text[start - 1].isWhitespace())) return null
        val rest = text.substring(start + 1)
        return if (rest.contains('\n') || rest.endsWith("  ") || (rest.contains(' ') && !rest.startsWith("\""))) null else rest.removePrefix("\"")
    }

    fun insertPath(text: String, path: String, dir: Boolean): String {
        val head = text.substring(0, text.lastIndexOf('@'))
        val quoted = ' ' in path
        return head + "@" + (if (quoted) "\"" else "") + path + (if (dir) "/" else (if (quoted) "\" " else " "))
    }

    /** (text to insert, is a directory). Folders first, then newest files. */
    fun files(dir: File, typed: String): List<Pair<String, Boolean>> {
        val prefix = typed.substringBeforeLast('/', "")
        val name = typed.substringAfterLast('/')
        val found = dir.listFiles() ?: return emptyList()
        return found.filter { it.name.contains(name, ignoreCase = true) && (name.startsWith(".") || !it.name.startsWith(".")) }
            .sortedWith(
                compareBy<File> { !it.name.startsWith(name, ignoreCase = true) }.thenBy { !it.isDirectory }.thenByDescending { if (it.isDirectory) 0 else it.lastModified() }
                    .thenBy { it.name.lowercase() },
            ).take(30)
            .map { (if (typed.contains('/')) "$prefix/${it.name}" else it.name) to it.isDirectory }
    }
}

internal fun effortLabel(id: String) = when (id) {
    "" -> "Effort"
    "xhigh" -> "Extra high"
    else -> id.replaceFirstChar { it.uppercase() }
}

@Composable
fun Composer(state: AppState, chat: Chat, go: (Screen) -> Unit, openChats: () -> Unit) {
    var value by remember(chat) { mutableStateOf(TextFieldValue(chat.draft, TextRange(chat.draft.length))) }
    // A draft can also be set from outside: an idea that was tapped, or text shared by another app.
    if (value.text != chat.draft) value = TextFieldValue(chat.draft, TextRange(chat.draft.length))
    val text = value.text
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    var sent by remember { mutableStateOf("" to 0L) }
    val c = MaterialTheme.colorScheme
    val agent = state.agent(chat.meta.engine)
    var menu by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<Pair<String, Boolean>>>(emptyList()) }

    fun set(s: String) {
        value = TextFieldValue(s, TextRange(s.length))
        chat.draft = s
    }

    /** True if the app answered it. */
    fun appCommand(line: String): Boolean {
        val name = line.drop(1).substringBefore(' ')
        val arg = line.substringAfter(' ', "").trim()
        when (name) {
            "new", "clear" -> state.newChat(chat.meta.engine)
            "chats" -> openChats()
            "agent" -> {
                val a = state.agents.firstOrNull { it.spec.label.startsWith(arg, true) || it.spec.id.startsWith(arg, true) }
                if (arg.isEmpty() || a == null) menu = "model" else pickAgent(state, a, go)
            }
            "model" -> {
                val m = agent.models.firstOrNull { it.id.equals(arg, true) || it.label.equals(arg, true) }
                    ?: agent.models.firstOrNull { arg.isNotEmpty() && it.label.contains(arg, true) }
                if (arg.isEmpty() || m == null) menu = "model" else chat.setModel(m.id, chat.meta.effort)
            }
            "effort" -> if (arg.isEmpty()) menu = "model" else chat.setModel(chat.meta.model, arg.lowercase())
            "mode" -> menu = "mode"
            "usage" -> go(Screen.USAGE)
            "commands" -> go(Screen.COMMANDS)
            "rename" -> if (arg.isNotEmpty()) chat.rename(arg) else menu = "rename"
            "stop" -> chat.interrupt()
            "login" -> go(Screen.SETUP)
            "settings" -> go(Screen.SETTINGS)
            else -> return false
        }
        state.rememberChoices(chat)
        return true
    }

    fun submit() {
        val t = text.trim()
        val files = chat.attachments.toList()
        if (t.isEmpty() && files.isEmpty()) return
        // Without focus too, or the keyboard is back as soon as the app is. Losing it makes the
        // keyboard commit the word it was working on, so the box is emptied after that, and a
        // commit that comes later still is not taken for typing.
        sent = text to System.currentTimeMillis()
        keyboard?.hide()
        focusManager.clearFocus()
        set("")
        if (t.startsWith("/") && appCommand(t)) return
        chat.attachments.clear()
        chat.send(t, files)
    }

    val typed = Complete.slash(text)
    if (typed != null) LaunchedEffect(agent) { if (agent.commands.isEmpty()) agent.fetchCatalog() }
    val commands = remember(typed, agent.commands) {
        if (typed == null) emptyList()
        else Complete.rank((APP_COMMANDS + agent.commands).distinctBy { it.name }, typed)
    }
    val at = if (typed == null) Complete.at(text) else null
    LaunchedEffect(at, chat.meta.cwd) {
        if (at == null) {
            files = emptyList()
        } else {
            delay(60)
            files = withContext(Dispatchers.IO) {
                val dir = at.substringBeforeLast('/', if (at.startsWith("/")) "/" else "")
                val guest = if (dir.startsWith("/")) dir else chat.meta.cwd.trimEnd('/') + "/" + dir
                Complete.files(state.phone.file(guest), at)
            }
        }
    }
    val argsOf = if (typed == null && text.startsWith("/")) {
        (APP_COMMANDS + agent.commands).firstOrNull { it.name == text.drop(1).substringBefore(' ') }
    } else {
        null
    }

    val sendable = text.isNotBlank() || chat.attachments.isNotEmpty()
    Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
        val box = RoundedCornerShape(24.dp)
        Column(Modifier.fillMaxWidth().clip(box).background(c.surfaceContainerHigh).border(1.dp, c.outlineVariant, box)) {
            if (commands.isNotEmpty()) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp).padding(top = 6.dp)) {
                    items(commands, key = { it.name }) { cmd ->
                        Suggestion("/" + cmd.name + (if (cmd.hint.isEmpty()) "" else " " + cmd.hint), cmd.description) {
                            if (cmd in APP_COMMANDS && !cmd.hint.startsWith("<")) { set(""); appCommand("/" + cmd.name) } else set("/" + cmd.name + " ")
                        }
                    }
                }
                HorizontalDivider(color = c.outlineVariant)
            } else if (files.isNotEmpty()) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(top = 6.dp)) {
                    items(files, key = { it.first }) { (path, dir) ->
                        Suggestion(path + if (dir) "/" else "", "") { set(Complete.insertPath(text, path, dir)) }
                    }
                }
                HorizontalDivider(color = c.outlineVariant)
            } else if (argsOf != null && (argsOf.hint.isNotEmpty() || argsOf.description.isNotEmpty())) {
                Text(
                    listOf(argsOf.hint, argsOf.description).filter { it.isNotEmpty() }.joinToString("  "),
                    Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (chat.attachments.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (a in chat.attachments.toList()) FileChip(a.name, a.image) { chat.attachments.remove(a) }
                }
            }
            Box(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 4.dp)) {
                if (text.isEmpty()) Text("Message ${agent.spec.label}", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
                BasicTextField(
                    value,
                    { v ->
                        val late = v.text.isNotEmpty() && chat.draft.isEmpty() && v.text.trim() == sent.first.trim() && System.currentTimeMillis() - sent.second < 700
                        if (late) value = TextFieldValue("") else { value = v; chat.draft = v.text }
                    },
                    Modifier.fillMaxWidth().heightIn(max = 160.dp).focusRequester(focus),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface),
                    cursorBrush = SolidColor(c.primary),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                )
            }
            Row(Modifier.padding(start = 4.dp, end = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.plus, "Add photos, files or a command", c.onSurfaceVariant) { menu = "add" }
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(chipText(agent, chat.meta.model, chat.meta.effort)) { menu = "model" }
                    val mode = agent.spec.modes.firstOrNull { it.id == chat.meta.mode } ?: agent.spec.modes.first()
                    Chip(mode.label, warn = mode.id == FULL) { menu = "mode" }
                }
                Spacer(Modifier.width(6.dp))
                val stop = chat.busy && !sendable
                FilledIconButton(
                    { if (stop) chat.interrupt() else submit() }, Modifier.size(44.dp), enabled = stop || sendable,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (stop) c.surfaceContainerHighest else c.primary, contentColor = if (stop) c.onSurface else c.onPrimary,
                        disabledContainerColor = c.surfaceContainerHighest, disabledContentColor = c.onSurfaceVariant.copy(alpha = 0.5f),
                    ),
                ) { Icon(if (stop) Icons.stop else Icons.up, if (stop) "Stop" else "Send", Modifier.size(22.dp)) }
            }
        }
    }
    when (menu) {
        "model" -> ModelSheet(state, chat, go) { menu = "" }
        "mode" -> ModeSheet(state, chat) { menu = "" }
        "add" -> AddSheet(state, chat, insert = { set(if (it == "/") "/" else text + (if (text.isEmpty() || text.last().isWhitespace()) "" else " ") + it); focus.requestFocus(); keyboard?.show() }, go = go) { menu = "" }
        "rename" -> RenameDialog(chat) { menu = "" }
    }
}

internal fun agentNote(a: Agent) = when {
    !a.installed -> "Not installed"
    a.signedIn == null -> "Checking"
    a.signedIn == false -> "Not signed in"
    else -> "Ready"
}

/** A chat belongs to one agent, so choosing another one opens a chat with it. */
internal fun pickAgent(state: AppState, a: Agent, go: (Screen) -> Unit) {
    if (!a.ready) {
        go(Screen.SETUP)
        return
    }
    if (state.current?.meta?.engine != a.spec.id || state.current == null) state.newChat(a.spec.id)
    go(Screen.CHAT)
}

@Composable
private fun Suggestion(title: String, detail: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp)) {
        Text(title, style = Mono, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail.isNotEmpty()) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Chip(label: String, warn: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).heightIn(min = 40.dp).padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = if (warn) c.secondary else c.onSurfaceVariant, fontWeight = if (warn) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
        Icon(Icons.expand, null, Modifier.size(16.dp), tint = if (warn) c.secondary else c.onSurfaceVariant)
    }
}
