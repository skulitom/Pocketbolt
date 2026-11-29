package app.pocketbolt.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketbolt.AppState
import app.pocketbolt.Screen
import app.pocketbolt.appState
import app.pocketbolt.chat.Chat
import app.pocketbolt.chat.Item
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(state: AppState, chat: Chat, go: (Screen) -> Unit, openChats: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        if (chat.items.isEmpty()) Welcome(state, chat, go, Modifier.weight(1f)) else Transcript(chat, Modifier.weight(1f))
        Composer(state, chat, go, openChats)
    }
}

private val IDEAS = listOf(
    "What is using the space on this phone?",
    "Sort my Downloads folder into subfolders by type",
    "Find duplicate photos, and show me before deleting any",
    "Make the newest video small enough to send",
)

@Composable
private fun Welcome(state: AppState, chat: Chat, go: (Screen) -> Unit, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val low = maxHeight < 360.dp
        Column(
            Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!low) {
                Mascot(Mood.IDLE, 3f)
                Spacer(Modifier.height(12.dp))
            }
            Text("What shall we do?", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(14.dp))
            AgentChips(state, state.agent(chat.meta.engine)) { pickAgent(state, it, go) }
            Spacer(Modifier.height(14.dp))
            for (idea in IDEAS) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(c.surfaceContainer)
                        .clickable { chat.draft = idea }.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) { Text(idea, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

/** What the list shows: one item, or the run of thinking and tool steps between two of them. */
internal data class Part(val from: Int, val to: Int, val steps: Boolean)

internal fun parts(items: List<Item>): List<Part> {
    val out = ArrayList<Part>()
    var i = 0
    while (i < items.size) {
        val step = isStep(items[i])
        var j = i
        if (step) while (j + 1 < items.size && isStep(items[j + 1])) j++
        out += Part(i, j, step)
        i = j + 1
    }
    return out
}

private fun isStep(i: Item) = i is Item.Tool || (i is Item.Text && i.thinking)

@Composable
private fun Transcript(chat: Chat, modifier: Modifier) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val items = chat.items
    // reverseLayout keeps the newest content pinned to the bottom while it grows.
    val rows by remember(chat) { derivedStateOf { parts(items) } }
    val count = rows.size
    val far by remember { derivedStateOf { list.firstVisibleItemIndex > 1 } }
    LaunchedEffect(chat.meta.id) { list.scrollToItem(0) }
    LaunchedEffect(count) { if (list.firstVisibleItemIndex <= 2) list.scrollToItem(0) }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(
            Modifier.fillMaxSize(), list, reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (chat.busy) item("busy") { Busy(chat, count) }
            else (items.lastOrNull() as? Item.Text)?.let { t -> if (!t.thinking) item("actions") { Actions(t.text) } }
            items(count, key = { rows.getOrNull(count - 1 - it)?.from ?: -it }) { n ->
                val p = rows.getOrNull(count - 1 - n) ?: return@items
                if (p.steps) Steps(chat, p) else items.getOrNull(p.from)?.let { ItemView(chat, it) }
            }
        }
        if (far) {
            SmallFloatingActionButton(
                { scope.launch { list.animateScrollToItem(0) } }, Modifier.align(Alignment.BottomEnd).padding(12.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
            ) { Icon(Icons.down, "To the newest", Modifier.size(20.dp)) }
        }
    }
}

@Composable
private fun Busy(chat: Chat, count: Int) {
    val all by LocalContext.current.appState.runs.all.collectAsState()
    val waits = remember(all, count, chat.items.lastOrNull()) { chat.waitsForPerson }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(chat) { while (true) { delay(1000); tick++ } }
    val secs = tick.let { (System.currentTimeMillis() - chat.since) / 1000 }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Mascot(if (waits) Mood.WAIT else Mood.WORK)
        Spacer(Modifier.width(10.dp))
        Text(
            (if (!chat.up) "Starting" else if (waits) "Waiting for you" else "Working") + if (secs < 5) "" else "  " + span(secs),
            style = MaterialTheme.typography.bodySmall, color = if (waits) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun span(secs: Long) = if (secs < 60) "$secs s" else if (secs < 3600) "${secs / 60} min ${secs % 60} s" else "${secs / 3600} h ${secs % 3600 / 60} min"

@Composable
private fun Actions(text: String) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    var done by remember(text) { mutableStateOf(false) }
    LaunchedEffect(done) { if (done) { delay(1500); done = false } }
    Row {
        IconBtn(if (done) Icons.check else Icons.copy, if (done) "Copied" else "Copy reply", c.onSurfaceVariant, 18) { copy(ctx, text); done = true }
        IconBtn(Icons.share, "Share reply", c.onSurfaceVariant, 18) { shareText(ctx, text) }
    }
}

fun shareText(ctx: android.content.Context, text: String) =
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

/** Thinking and tool steps, folded into one line that says what is going on or what was done. */
@Composable
private fun Steps(chat: Chat, p: Part) {
    val c = MaterialTheme.colorScheme
    var open by rememberSaveable(chat.meta.id, p.from) { mutableStateOf(false) }
    val steps = chat.items.subList(p.from.coerceAtMost(chat.items.size), (p.to + 1).coerceAtMost(chat.items.size)).toList()
    val tools = steps.filterIsInstance<Item.Tool>()
    val last = chat.busy && p.to == chat.items.lastIndex
    val failed = tools.count { it.error }
    val label = when {
        last -> tools.lastOrNull { !it.done }?.title ?: if (steps.lastOrNull() is Item.Text) "Thinking" else tools.lastOrNull()?.title ?: "Thinking"
        tools.isEmpty() -> "Thought about it"
        tools.size == 1 -> tools[0].title
        else -> "${tools.size} steps: " + tools.map { it.title }.distinct().joinToString(", ")
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerLow)) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 44.dp).padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(24.dp)) {
                when {
                    last && (tools.any { !it.done } || steps.last() is Item.Text) -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    tools.isEmpty() -> Icon(Icons.bolt, null, Modifier.size(15.dp), tint = c.onSurfaceVariant)
                    failed > 0 -> Text("!", color = c.error, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    else -> Icon(Icons.check, "Done", Modifier.size(16.dp), tint = c.primary)
                }
            }
            Text(
                label + if (failed > 0 && !last) " ($failed failed)" else "", Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(if (open) Icons.collapse else Icons.expand, if (open) "Hide steps" else "Show steps", Modifier.size(18.dp), tint = c.onSurfaceVariant)
        }
        if (open) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (s in steps) when (s) {
                    is Item.Tool -> ToolCard(s)
                    is Item.Text -> Text(s.text.trim(), Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun ItemView(chat: Chat, item: Item) {
    val c = MaterialTheme.colorScheme
    when (item) {
        is Item.User -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (f in item.files) FileChip(f.name, f.image)
            if (item.text.isNotBlank()) SelectionContainer {
                Text(
                    item.text,
                    Modifier.padding(start = 48.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                        .background(c.primaryContainer).padding(horizontal = 14.dp, vertical = 10.dp),
                    color = c.onPrimaryContainer, style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        is Item.Text -> Markdown(chat, item.key, item.text)
        is Item.Tool -> ToolCard(item)
        is Item.Ask -> AskCard(chat, item)
        is Item.RunCard -> RunCard(item.run)
        is Item.Note -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (item.error) c.errorContainer else c.surfaceContainer).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyMedium, color = if (item.error) c.onErrorContainer else c.onSurfaceVariant) }
            if (item.resume && !chat.busy && item === chat.items.lastOrNull()) SmallButton("Continue", filled = true) { chat.resume(item) }
        }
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
private fun Table(t: Md.Block.Table, inline: (String) -> AnnotatedString) {
    val cols = t.rows.maxOf { it.size }
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerLow).horizontalScroll(rememberScrollState())) {
        for (k in 0 until cols) {
            Column {
                t.rows.forEachIndexed { r, row ->
                    Text(
                        inline(row.getOrElse(k) { "" }),
                        Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
