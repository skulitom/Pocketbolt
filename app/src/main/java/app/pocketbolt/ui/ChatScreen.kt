package app.pocketbolt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.pocketbolt.AppState
import app.pocketbolt.Screen
import app.pocketbolt.appState
import app.pocketbolt.chat.Chat
import app.pocketbolt.chat.Item

@Composable
fun ChatScreen(state: AppState, chat: Chat, go: (Screen) -> Unit, openChats: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        Transcript(chat, Modifier.weight(1f))
        Composer(state, chat, go, openChats)
    }
}

@Composable
private fun Transcript(chat: Chat, modifier: Modifier) {
    val list = rememberLazyListState()
    val items = chat.items
    // reverseLayout keeps the newest content pinned to the bottom while it grows.
    val count by remember(chat) { derivedStateOf { items.size } }
    LaunchedEffect(chat.meta.id) { list.scrollToItem(0) }
    LaunchedEffect(count) { if (list.firstVisibleItemIndex <= 2) list.scrollToItem(0) }
    if (count == 0) {
        Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Mascot(Mood.IDLE, 4f)
                Spacer(Modifier.height(20.dp))
                Text(
                    "Ask about anything on this phone: find files, tidy Downloads, convert video, run a script.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        }
        return
    }
    LazyColumn(
        modifier.fillMaxWidth(), list, reverseLayout = true,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (chat.busy) {
            item("busy") {
                val all by LocalContext.current.appState.runs.all.collectAsState()
                val waits = remember(all, count, chat.items.lastOrNull()) { chat.waitsForPerson }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Mascot(if (waits) Mood.WAIT else Mood.WORK)
                    Spacer(Modifier.width(10.dp))
                    Text(if (!chat.up) "Starting" else if (waits) "Waiting for you" else "Working", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(count, key = { items.size - 1 - it }) { i ->
            items.getOrNull(items.size - 1 - i)?.let { ItemView(chat, it) }
        }
    }
}

@Composable
private fun ItemView(chat: Chat, item: Item) {
    val c = MaterialTheme.colorScheme
    when (item) {
        is Item.User -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SelectionContainer {
                Text(
                    item.text,
                    Modifier.padding(start = 40.dp).clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                        .background(c.primaryContainer).padding(horizontal = 14.dp, vertical = 10.dp),
                    color = c.onPrimaryContainer, style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        is Item.Text -> if (item.thinking) Thinking(item) else Markdown(chat, item.key, item.text)
        is Item.Tool -> ToolCard(item)
        is Item.Ask -> AskCard(chat, item)
        is Item.RunCard -> RunCard(item.run)
        is Item.Note -> Text(
            item.text,
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (item.error) c.errorContainer else c.surfaceContainer).padding(10.dp),
            style = MaterialTheme.typography.bodyMedium, color = if (item.error) c.onErrorContainer else c.onSurfaceVariant,
        )
    }
}

@Composable
private fun Thinking(t: Item.Text) {
    var open by rememberSaveable(t.key) { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clickable { open = !open }) {
        Text(if (open) "Thinking" else "Thought about it", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        if (open) Text(t.text.trim(), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
    }
}

@Composable
fun Markdown(chat: Chat?, key: String, text: String) {
    val c = MaterialTheme.colorScheme
    val blocks = remember(text) { Md.parse(text) }
    fun inline(s: String) = Md.inline(s, c.onSurface, c.surfaceContainerHighest, c.primary)
    SelectionContainer {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (b in blocks) when (b) {
                is Md.Block.Para -> Text(inline(b.text), style = MaterialTheme.typography.bodyLarge)
                is Md.Block.Head -> Text(
                    inline(b.text), Modifier.padding(top = 4.dp),
                    style = if (b.level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                )
                is Md.Block.Code -> CodeCard(chat, "$key#${b.index}", b)
                is Md.Block.Item -> Row(Modifier.padding(start = (b.depth.coerceAtMost(4) * 14).dp)) {
                    Text(b.marker, Modifier.widthIn(min = 20.dp).padding(end = 6.dp), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
                    Text(inline(b.text), style = MaterialTheme.typography.bodyLarge)
                }
                is Md.Block.Quote -> Row {
                    Box(Modifier.width(3.dp).heightIn(min = 20.dp).background(c.outline))
                    Text(inline(b.text), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
                }
                is Md.Block.Table -> Table(b, ::inline)
                Md.Block.Rule -> HorizontalDivider(color = c.outlineVariant)
            }
        }
    }
}

@Composable
private fun Table(t: Md.Block.Table, inline: (String) -> androidx.compose.ui.text.AnnotatedString) {
    val cols = t.rows.maxOf { it.size }
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).clip(RoundedCornerShape(8.dp)).background(c.surfaceContainerLow)) {
        for (k in 0 until cols) {
            Column {
                t.rows.forEachIndexed { r, row ->
                    Text(
                        inline(row.getOrElse(k) { "" }),
                        Modifier.widthIn(max = 220.dp).padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
