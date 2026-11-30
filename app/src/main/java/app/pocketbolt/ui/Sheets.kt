package app.pocketbolt.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketbolt.Agent
import app.pocketbolt.AppState
import app.pocketbolt.Screen
import app.pocketbolt.chat.Chat
import app.pocketbolt.engine.Choice
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.ModelInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            if (title.isNotEmpty()) SheetHead(title)
            content()
        }
    }
}

@Composable
fun SheetHead(text: String) = Text(
    text, Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
fun Option(label: String, hint: String = "", selected: Boolean = false, icon: ImageVector? = null, warn: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(22.dp), tint = c.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (warn) c.secondary else if (selected) c.primary else c.onSurface,
            )
            if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
        if (selected) Icon(Icons.check, "Chosen", Modifier.padding(start = 12.dp).size(20.dp), tint = if (warn) c.secondary else c.primary)
    }
}

/** The model a chat uses, as people would name it. */
internal fun modelName(a: Agent, id: String): String {
    val m = a.models.firstOrNull { it.id == id } ?: a.models.first()
    return if (m.id.isEmpty() && m.hint.isNotEmpty()) m.hint else m.label
}

/** Agent, model and effort. A chat belongs to one agent: choosing another opens a chat with it. */
@Composable
fun ModelSheet(state: AppState, chat: Chat, go: (Screen) -> Unit, onClose: () -> Unit) {
    val agent = state.agent(chat.meta.engine)
    Sheet("", onClose) {
        SheetHead("Agent")
        AgentChips(state, agent, Modifier.padding(horizontal = 20.dp)) { a ->
            if (a !== agent) {
                onClose()
                pickAgent(state, a, go)
            }
        }
        if (agent.limits != null) {
            SheetHead("Usage left")
            Column(Modifier.fillMaxWidth().clickable { onClose(); go(Screen.USAGE) }.padding(horizontal = 20.dp, vertical = 4.dp)) { UsageRows(agent, modelName(agent, chat.meta.model)) }
        }
        val m = agent.models.firstOrNull { it.id == chat.meta.model } ?: agent.models.first()
        if (m.efforts.isNotEmpty()) {
            SheetHead("Effort")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (e in listOf("") + m.efforts) {
                    FilterChip(chat.meta.effort == e, { chat.setModel(chat.meta.model, e); state.rememberChoices(chat) }, { Text(if (e.isEmpty()) "Default" else effortLabel(e)) })
                }
            }
        }
        SheetHead("Model")
        for (o in agent.models) {
            Option(if (o.id.isEmpty() && o.hint.isNotEmpty()) "Default (${o.hint})" else o.label, if (o.id.isEmpty()) "" else o.hint, o.id == m.id) {
                chat.setModel(o.id, chat.meta.effort.takeIf { it in o.efforts }.orEmpty())
                state.rememberChoices(chat)
                onClose()
            }
        }
    }
}

@Composable
fun AgentChips(state: AppState, current: Agent?, modifier: Modifier = Modifier, pick: (Agent) -> Unit) {
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in state.agents) FilterChip(a === current, { pick(a) }, { Text(if (a.ready || a === current) a.spec.label + leftOf(a) else "${a.spec.label} (set up)") })
    }
}

@Composable
fun ModeSheet(state: AppState, chat: Chat, onClose: () -> Unit) {
    val agent = state.agent(chat.meta.engine)
    var confirm by remember { mutableStateOf<Choice?>(null) }
    Sheet("How ${agent.spec.label} works", onClose) {
        for (o in agent.spec.modes) {
            Option(o.label, o.hint, o.id == chat.meta.mode, warn = o.id == FULL) {
                if (o.id == FULL && !state.fullAccepted(agent.spec.id)) confirm = o
                else {
                    chat.setMode(o)
                    state.rememberChoices(chat)
                    onClose()
                }
            }
        }
    }
    confirm?.let { o ->
        AlertDialog(
            { confirm = null },
            title = { Text("Give ${agent.spec.label} full access?") },
            text = {
                Text(
                    "It runs any command and changes or deletes any file it can reach, without asking, also while you are not looking. " +
                        "Nothing reviews what it does, and Android has no undo. Something it reads, such as a web page or a file, could talk it into things you did not want.\n\n" +
                        "Use it for work you could redo, and keep a backup of photos and documents you care about.",
                )
            },
            confirmButton = {
                TextButton({
                    state.acceptFull(agent.spec.id)
                    chat.setMode(o)
                    state.rememberChoices(chat)
                    confirm = null
                    onClose()
                }) { Text("Give full access", color = MaterialTheme.colorScheme.secondary) }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } },
        )
    }
}

/** What can be put into a message. */
@Composable
fun AddSheet(state: AppState, chat: Chat, insert: (String) -> Unit, go: (Screen) -> Unit, onClose: () -> Unit) {
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { state.attach(chat, it); onClose() }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { state.attach(chat, it); onClose() }
    Sheet("Add to your message", onClose) {
        Option("Photos and videos", icon = Icons.photo) { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        Option("Files", icon = Icons.file) { files.launch(arrayOf("*/*")) }
        Option("A path on this phone", "Type @ in a message to get here", icon = Icons.folder) { insert("@"); onClose() }
        Option("A slash command", "Type / at the start of a message", icon = Icons.slash) { insert("/"); onClose() }
        Option("Run a command yourself", icon = Icons.terminal) { onClose(); go(Screen.COMMANDS) }
    }
}

@Composable
fun RenameDialog(chat: Chat, onClose: () -> Unit) {
    var text by remember { mutableStateOf(chat.meta.title) }
    AlertDialog(
        onClose,
        title = { Text("Rename chat") },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton({ chat.rename(text.trim()); onClose() }, enabled = text.isNotBlank()) { Text("Rename") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** A file that goes along with a message, or went with it. */
@Composable
fun FileChip(name: String, image: Boolean, onRemove: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.clip(RoundedCornerShape(10.dp)).background(c.surfaceContainerHighest).padding(start = 10.dp, end = if (onRemove == null) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (image) Icons.photo else Icons.file, null, Modifier.size(16.dp), tint = c.onSurfaceVariant)
        Text(
            if (name.length > 28) name.take(16) + "…" + name.takeLast(10) else name,
            Modifier.padding(horizontal = 8.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurface, maxLines = 1,
        )
        if (onRemove != null) IconBtn(Icons.close, "Remove $name", c.onSurfaceVariant, 16, modifier = Modifier.size(40.dp), onClick = onRemove)
    }
}

/** The effort, for a chip that already says the model. */
internal fun chipText(a: Agent, model: String, effort: String): String {
    val known = (a.models.firstOrNull { it.id == model } ?: a.models.firstOrNull() ?: ModelInfo("", "Default")).efforts
    return modelName(a, model) + if (effort.isNotEmpty() && effort in known) " · " + effortLabel(effort) else ""
}
