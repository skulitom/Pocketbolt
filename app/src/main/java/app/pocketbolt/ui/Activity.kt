package app.pocketbolt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.pocketbolt.AppState
import app.pocketbolt.appState
import app.pocketbolt.chat.Chat
import app.pocketbolt.chat.Item
import app.pocketbolt.engine.Process
import app.pocketbolt.engine.Trace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How long an agent may say nothing at all, with no tool of its own running, before the person is told. */
internal const val QUIET_SECS = 60L

/** What is going on, for someone who wonders whether anything is. */
internal class Doing(val label: String, val tool: Item.Tool?, val thought: String, val quiet: Long, val stuck: Boolean)

internal fun doing(chat: Chat, waits: Boolean, now: Long): Doing {
    val last = chat.items.lastOrNull()
    val tool = chat.items.lastOrNull { it is Item.Tool && !it.done } as? Item.Tool
    val thinking = (last as? Item.Text)?.takeIf { it.thinking }
    val quiet = ((now - (chat.trace?.heard ?: chat.since)) / 1000).coerceAtLeast(0)
    val label = when {
        waits -> "Waiting for you"
        !chat.up -> "Starting"
        tool != null -> tool.title.ifBlank { "Running a tool" }
        thinking != null && quiet < 20 -> "Thinking"
        last is Item.Text && quiet < 20 -> "Writing"
        else -> chat.phase.ifEmpty { "Working" }
    }
    return Doing(label, tool, thinking?.text?.trim().orEmpty(), quiet, !waits && tool == null && quiet >= QUIET_SECS)
}

/** The row under a chat whose agent is working. Tap it to see what it thinks and does. */
@Composable
fun Busy(chat: Chat, count: Int) {
    val state = LocalContext.current.appState
    val c = MaterialTheme.colorScheme
    val all by state.runs.all.collectAsState()
    val waits = remember(all, count, chat.items.lastOrNull()) { chat.waitsForPerson }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(chat) { while (true) { delay(1000); tick++ } }
    var open by rememberSaveable(chat.meta.id) { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    val now = tick.let { System.currentTimeMillis() }
    val secs = (now - chat.since) / 1000
    val d = doing(chat, waits, now)
    val tint = if (waits || d.stuck) c.secondary else c.onSurfaceVariant
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open = !open }.heightIn(min = 48.dp).padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Mascot(if (waits) Mood.WAIT else if (d.stuck) Mood.IDLE else Mood.WORK)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    d.label + if (secs < 5) "" else "  " + span(secs), style = MaterialTheme.typography.bodySmall, color = tint,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium,
                )
                if (d.stuck) Text("Nothing heard from it for ${span(d.quiet)}", style = MaterialTheme.typography.bodySmall, color = c.secondary)
                else if (!open && d.thought.isNotEmpty()) {
                    Text(d.thought.takeLast(220), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.StartEllipsis)
                }
            }
            Icon(if (open) Icons.collapse else Icons.expand, if (open) "Hide what it is doing" else "Show what it is doing", Modifier.size(18.dp), tint = c.onSurfaceVariant)
        }
        if (open || d.stuck) {
            Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(c.surfaceContainerLow).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (open) {
                    val scroll = rememberScrollState()
                    LaunchedEffect(d.thought) { scroll.scrollTo(scroll.maxValue) }
                    if (d.thought.isNotEmpty()) SelectionContainer {
                        Text(d.thought, Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(scroll), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    }
                    d.tool?.let { t ->
                        if (t.detail.isNotBlank()) CardBox { Code(t.detail, 140, command = true) }
                        if (t.output.isNotBlank()) CardBox { Output(t.output.trimEnd(), 180) }
                    }
                    Programs(4)
                    Text(
                        "Last heard from it " + (if (d.quiet < 3) "just now" else span(d.quiet) + " ago") + (if (d.thought.isEmpty() && d.tool == null) ". It has not shared any thoughts yet." else "."),
                        style = MaterialTheme.typography.bodySmall, color = if (d.stuck) c.secondary else c.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton("Details") { details = true }
                    if (d.stuck || secs > 60) SmallButton("Restart") { chat.restart() }
                }
            }
        }
    }
    if (details) ActivityView(state, chat) { details = false }
}

/** Programs that use the processor now, busiest first. A command that reads the whole storage shows here even when the agent says nothing. */
@Composable
private fun Programs(max: Int) {
    val c = MaterialTheme.colorScheme
    var rows by remember { mutableStateOf<List<Pair<Process, Int>>>(emptyList()) }
    LaunchedEffect(Unit) {
        var before = emptyMap<Int, Long>()
        var t = System.nanoTime()
        while (true) {
            val (list, at) = withContext(Dispatchers.IO) { Process.all() to System.nanoTime() }
            val ticks = ((at - t) / 1e9 * 100).coerceAtLeast(1.0)
            rows = list.map { p -> p to (before[p.pid]?.let { ((p.cpu - it) * 100 / ticks).toInt() } ?: 0) }.sortedByDescending { it.second }
            before = list.associate { it.pid to it.cpu }
            t = at
            delay(2000)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((p, cpu) in rows.take(max)) Row {
            Text(if (cpu > 0) "$cpu%" else if (p.state == 'D') "disk" else "idle", Modifier.width(44.dp), style = Mono, color = if (cpu > 0 || p.state == 'D') c.primary else c.onSurfaceVariant)
            Text(visible(p.command), style = Mono, color = c.onSurfaceVariant, maxLines = if (max > 10) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun agentLog(state: AppState, chat: Chat): String {
    val (dir, prefix) = state.agent(chat.meta.engine).spec.log ?: return ""
    val f = state.guest.host(dir).listFiles().orEmpty().filter { it.name.startsWith(prefix) }.maxByOrNull { it.lastModified() } ?: return ""
    return f.name + "\n" + tail(f, 12_000).lines().takeLast(60).joinToString("\n") { it.take(300) }
}

private fun tail(f: File, bytes: Long): String = try {
    java.io.RandomAccessFile(f, "r").use { r ->
        r.seek((r.length() - bytes).coerceAtLeast(0))
        ByteArray((r.length() - r.filePointer).toInt()).also { r.readFully(it) }.decodeToString()
    }
} catch (_: Exception) {
    ""
}

/** Everything there is to know about a turn: what runs, what was said between the app and the agent, and the agent's own log. */
@Composable
fun ActivityView(state: AppState, chat: Chat, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    var lines by remember { mutableStateOf<List<Trace.Line>>(emptyList()) }
    var log by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(chat) {
        while (true) {
            lines = chat.trace?.all().orEmpty().asReversed()
            if (tick % 4 == 0) log = withContext(Dispatchers.IO) { agentLog(state, chat) }
            tick++
            delay(1000)
        }
    }
    val now = tick.let { System.currentTimeMillis() }
    val d = doing(chat, chat.waitsForPerson, now)
    val agent = state.agent(chat.meta.engine).spec.label
    fun report() = buildString {
        append("$agent, ${chat.meta.model.ifEmpty { "default model" }}, ${chat.meta.mode}\n")
        append(if (chat.busy) "${d.label}, for ${span((now - chat.since) / 1000)}; last heard ${span(d.quiet)} ago\n" else "Not working\n")
        append("\nPrograms\n").append(Process.all().joinToString("\n") { "${it.state} ${it.cpu} ${it.command}" })
        append("\n\nMessages, newest first\n").append(lines.joinToString("\n") { clock.format(Date(it.at)) + " " + mark(it.kind) + " " + it.text })
        if (log.isNotEmpty()) append("\n\n$agent's own log\n$log")
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.close, "Close", onClick = onClose)
                Text("Activity", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconBtn(Icons.copy, "Copy", c.onSurfaceVariant, 20) { copy(ctx, report()) }
                IconBtn(Icons.share, "Share", c.onSurfaceVariant, 20) { shareText(ctx, report()) }
            }
            SelectionContainer(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                if (chat.busy) d.label + "  " + span((now - chat.since) / 1000) else "$agent is not working",
                                style = MaterialTheme.typography.titleSmall, color = if (d.stuck) c.secondary else c.onSurface,
                            )
                            if (chat.trace != null) Text("Last heard from it ${if (d.quiet < 3) "just now" else span(d.quiet) + " ago"}", style = MaterialTheme.typography.bodySmall, color = if (chat.busy && d.stuck) c.secondary else c.onSurfaceVariant)
                        }
                    }
                    item { Title("Programs") ; Programs(14) }
                    item { Title("Messages, newest first") }
                    if (lines.isEmpty()) item { Text("None: $agent has not run in this chat since Pocketbolt was started.", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant) }
                    items(lines) { l ->
                        Text(
                            clock.format(Date(l.at)) + " " + mark(l.kind) + " " + l.text, style = Mono,
                            color = when (l.kind) { Trace.Kind.ERR, Trace.Kind.NOTE -> c.secondary; Trace.Kind.OUT -> c.primary; else -> c.onSurfaceVariant },
                        )
                    }
                    if (log.isNotEmpty()) {
                        item { Title("$agent's own log") }
                        item { Text(log, style = Mono, color = c.onSurfaceVariant) }
                    }
                }
            }
            if (chat.busy) Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Restart") { chat.restart(); onClose() }
                SmallButton("Stop") { chat.interrupt(); onClose() }
            } else TextButton(onClose, Modifier.padding(horizontal = 8.dp)) { Text("Close") }
        }
    }
}

private fun mark(k: Trace.Kind) = when (k) { Trace.Kind.IN -> "<"; Trace.Kind.OUT -> ">"; Trace.Kind.ERR -> "!"; Trace.Kind.NOTE -> "*" }

@Composable
private fun Title(s: String) = Text(s, Modifier.padding(top = 10.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
