package app.pocketbolt.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketbolt.AppState
import app.pocketbolt.Screen
import app.pocketbolt.chat.Chat
import java.util.Calendar

/** Where a moment falls for someone looking back at their chats. */
internal fun era(t: Long, now: Long): String {
    fun day(x: Long) = Calendar.getInstance().apply { timeInMillis = x; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    val days = Math.round((day(now) - day(t)) / 86_400_000.0)
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        days < 7 -> "This week"
        days < 31 -> "This month"
        else -> "Older"
    }
}

@Composable
fun ChatsDrawer(state: AppState, onPick: () -> Unit, go: (Screen) -> Unit) {
    val c = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    val all by state.runs.all.collectAsState()
    val chats = state.chats.filter { it.items.isNotEmpty() }.sortedByDescending { it.meta.updated }
    val q = query.trim()
    val found = if (q.isEmpty()) chats else chats.filter { ch -> ch.meta.title.contains(q, true) || state.agent(ch.meta.engine).spec.label.contains(q, true) || ch.lastWords.contains(q, true) }
    val now = System.currentTimeMillis()
    Column(Modifier.fillMaxSize().padding(top = 12.dp)) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Mascot(Mood.IDLE, 1f)
            Spacer(Modifier.width(12.dp))
            Text("Pocketbolt", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconBtn(Icons.plus, "New chat", c.primary) { state.newChat(); onPick() }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerHigh).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.search, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 12.dp)) {
                if (query.isEmpty()) Text("Search chats", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                BasicTextField(
                    query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary),
                )
            }
            if (query.isNotEmpty()) IconBtn(Icons.close, "Clear search", c.onSurfaceVariant, 18, modifier = Modifier.size(36.dp)) { query = "" }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            val busy = found.filter { it.busy }
            if (busy.isNotEmpty()) {
                item("h-running") { Era("Running") }
                for (ch in busy) item(ch.meta.id) { ChatRow(state, ch, all.size, onPick) }
            }
            found.filter { !it.busy }.groupBy { era(it.meta.updated, now) }.forEach { (name, list) ->
                item("h-$name") { Era(name) }
                for (ch in list) item(ch.meta.id) { ChatRow(state, ch, all.size, onPick) }
            }
            if (found.isEmpty()) item("none") {
                Text(if (q.isEmpty()) "No chats yet." else "Nothing matches.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
        }
        HorizontalDivider(color = c.outlineVariant)
        UsageGlance(state) { onPick(); go(Screen.USAGE) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            for ((label, icon, screen) in listOf(Triple("Commands", Icons.terminal, Screen.COMMANDS), Triple("Settings", Icons.settings, Screen.SETTINGS))) {
                TextButton({ onPick(); go(screen) }) {
                    Icon(icon, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label)
                }
            }
        }
    }
}

@Composable
private fun Era(name: String) = Text(
    name, Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium,
)

@Composable
private fun ChatRow(state: AppState, chat: Chat, @Suppress("UNUSED_PARAMETER") runsSeen: Int, onPick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val waits = chat.busy && chat.waitsForPerson
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (state.current === chat) c.surfaceContainerHighest else c.surfaceContainerLow)
            .clickable { state.current = chat; onPick() }.heightIn(min = 56.dp).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.CenterStart) {
            when {
                waits -> Box(Modifier.size(9.dp).clip(CircleShape).background(c.secondary))
                chat.busy -> CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                chat.meta.unread -> Box(Modifier.size(9.dp).clip(CircleShape).background(c.primary))
            }
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(
                chat.meta.title.ifEmpty { "New chat" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (chat.meta.unread || waits) FontWeight.SemiBold else FontWeight.Normal,
            )
            val ago = if (System.currentTimeMillis() - chat.meta.updated < DateUtils.MINUTE_IN_MILLIS) "just now" else DateUtils.getRelativeTimeSpanString(chat.meta.updated, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
            Text(
                state.agent(chat.meta.engine).spec.label + " · " + if (waits) "waiting for you" else if (chat.busy) chat.step.ifEmpty { "working" } else ago,
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = if (waits) c.secondary else c.onSurfaceVariant,
            )
        }
        Box {
            IconBtn(Icons.more, "More for ${chat.meta.title}", c.onSurfaceVariant, 18) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true }, leadingIcon = { Icon(Icons.edit, null, Modifier.size(18.dp)) })
                if (chat.busy) DropdownMenuItem({ Text("Stop") }, { menu = false; chat.interrupt() }, leadingIcon = { Icon(Icons.stop, null, Modifier.size(18.dp)) })
                DropdownMenuItem({ Text("Delete") }, { menu = false; state.deleteChat(chat) }, leadingIcon = { Icon(Icons.trash, null, Modifier.size(18.dp)) })
            }
        }
    }
    if (renaming) RenameDialog(chat) { renaming = false }
}
