package app.pocketbolt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.pocketbolt.appState
import app.pocketbolt.chat.Chat
import app.pocketbolt.chat.Item
import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.FULL
import app.pocketbolt.runs.Run
import app.pocketbolt.runs.RunState
import app.pocketbolt.runs.Target
import kotlinx.coroutines.delay

private val shape = RoundedCornerShape(16.dp)

@Composable
fun CardBox(accent: Boolean = false, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surfaceContainerLow)
            .border(1.dp, if (accent) c.primary.copy(alpha = 0.6f) else c.outlineVariant, shape),
    ) { content() }
}

@Composable
fun SmallButton(label: String, filled: Boolean = false, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    val pad = PaddingValues(horizontal = 18.dp, vertical = 0.dp)
    val m = Modifier.heightIn(min = 44.dp)
    val inside: @Composable () -> Unit = {
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label)
    }
    if (filled) Button(onClick, m, enabled, contentPadding = pad) { inside() }
    else OutlinedButton(onClick, m, enabled, contentPadding = pad, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) { inside() }
}

@Composable
private fun Header(label: String, trailing: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, Modifier.weight(1f).padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

fun copy(ctx: Context, text: String) = ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pocketbolt", text))

@Composable
private fun CopyButton(text: () -> String) {
    val ctx = LocalContext.current
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(done) { if (done) { delay(1200); done = false } }
    IconBtn(if (done) Icons.check else Icons.copy, if (done) "Copied" else "Copy", MaterialTheme.colorScheme.onSurfaceVariant, 18) { copy(ctx, text()); done = true }
}

/** Long output, with the whole screen to itself. */
@Composable
fun FullText(title: String, text: String, fromEnd: Boolean = false, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    var wrap by rememberSaveable { mutableStateOf(true) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.close, "Close", onClick = onClose)
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconBtn(Icons.wrap, if (wrap) "Do not wrap lines" else "Wrap lines", if (wrap) c.primary else c.onSurfaceVariant, 20) { wrap = !wrap }
                CopyButton { text }
                IconBtn(Icons.share, "Share", c.onSurfaceVariant, 20) { shareText(ctx, text.takeLast(100_000)) }
            }
            val scroll = rememberScrollState()
            LaunchedEffect(Unit) { if (fromEnd) scroll.scrollTo(scroll.maxValue) }
            SelectionContainer(Modifier.weight(1f)) {
                Text(
                    text, Modifier.fillMaxSize().verticalScroll(scroll).then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())).padding(16.dp),
                    style = Mono, softWrap = wrap, color = c.onSurface,
                )
            }
        }
    }
}

private fun targetName(t: Target) = if (t == Target.LINUX) "Ubuntu" else "Android shell"

/** A code block. Runnable ones get a Run button, and turn into a run card in place once pressed. */
@Composable
fun CodeCard(chat: Chat?, key: String, b: Md.Block.Code) {
    val target = Md.target(b.lang)
    val run = chat?.blockRuns?.get(key)
    if (run != null) {
        RunCard(run)
        return
    }
    CardBox {
        Header(if (target != null) targetName(target) else b.lang) { CopyButton { b.code } }
        Code(b.code, command = target != null)
        // Not until the fence is closed: half a command must never be runnable.
        if (target != null && chat != null && b.closed && b.code.isNotBlank()) {
            Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                SmallButton("Run", filled = true, icon = Icons.play) { chat.runBlock(key, b.code, target) }
            }
        }
    }
}

/** [command]: something to be run or approved, so all of it has to be readable: wrapped, nothing invisible, and it says when there is more. */
@Composable
fun Code(text: String, maxHeight: Int = 360, command: Boolean = false) {
    val scroll = rememberScrollState()
    SelectionContainer {
        Text(
            if (command) remember(text) { visible(text) } else text,
            Modifier.fillMaxWidth().heightIn(max = maxHeight.dp).verticalScroll(scroll)
                .then(if (command) Modifier else Modifier.horizontalScroll(rememberScrollState())).padding(12.dp),
            style = if (command) Mono.copy(textDirection = TextDirection.Ltr) else Mono, softWrap = command,
        )
    }
    if (command) More(scroll)
}

@Composable
private fun More(scroll: ScrollState) {
    if (scroll.maxValue in 1..<Int.MAX_VALUE) {
        Text(
            if (scroll.value < scroll.maxValue) "There is more below: scroll to read all of it." else "That is the end of it.",
            Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = if (scroll.value < scroll.maxValue) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Live output. Follows the end unless the person has scrolled up. */
@Composable
fun Output(text: String, maxHeight: Int = 260) {
    val scroll = rememberScrollState()
    var max by remember { mutableIntStateOf(0) }
    LaunchedEffect(text, scroll.maxValue) {
        if (scroll.value >= max - 40) scroll.scrollTo(scroll.maxValue)
        max = scroll.maxValue
    }
    SelectionContainer {
        Text(
            text,
            Modifier.fillMaxWidth().heightIn(max = maxHeight.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 8.dp),
            style = Mono, color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
fun RunCard(id: String, showCommand: Boolean = true) {
    val state = LocalContext.current.appState
    val all by state.runs.all.collectAsState()
    val r = all[id]
    if (r == null) {
        Text("This command's record was cleared.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val proposed = r.state == RunState.PROPOSED
    CardBox(accent = proposed) {
        Header(targetName(r.target) + " · " + r.cwd) { CopyButton { if (proposed) r.command else state.runs.log(id).takeIf { it.exists() }?.readText()?.take(200_000) ?: "" } }
        if (r.why.isNotEmpty()) {
            Text(r.why, Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp), style = MaterialTheme.typography.bodyMedium)
        }
        if (proposed) Proposal(r) else Ran(r, showCommand)
    }
}

@Composable
private fun Proposal(r: Run) {
    val state = LocalContext.current.appState
    var editing by rememberSaveable(r.id) { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    if (full) FullText("Command", remember(r.command) { visible(r.command) }) { full = false }
    var text by rememberSaveable(r.id) { mutableStateOf(r.command) }
    if (editing) {
        BasicTextField(
            text, { text = it },
            Modifier.fillMaxWidth().padding(8.dp).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)).padding(10.dp),
            textStyle = Mono.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
        )
    } else {
        Code(r.command, command = true)
    }
    Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Run", filled = true, icon = Icons.play) { state.runs.start(r.id, if (editing) text else null) }
        SmallButton(if (editing) "Undo edit" else "Edit") { if (editing) text = r.command; editing = !editing }
        SmallButton("Skip") { state.runs.dismiss(r.id) }
        if (!editing && (r.command.length > 600 || r.command.lines().size > 14)) IconBtn(Icons.fullscreen, "Read the whole command", MaterialTheme.colorScheme.onSurfaceVariant, 20) { full = true }
    }
}

@Composable
private fun Ran(r: Run, showCommand: Boolean) {
    val state = LocalContext.current.appState
    val c = MaterialTheme.colorScheme
    val tail by remember(r.id) { state.runs.tail(r.id) }.collectAsState()
    var open by rememberSaveable(r.id) { mutableStateOf(true) }
    if (showCommand) Column(Modifier.clickable { open = !open }) { Code(r.command, 160, command = true) }
    else if (r.state == RunState.RUNNING && tail.isEmpty()) Text("Starting", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
    if (r.state == RunState.DISMISSED) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Not run", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            SmallButton("Offer again") {
                state.runs.reoffer(r.id)
                state.chats.firstOrNull { it.meta.id == r.session }?.reoffered(r.id)
            }
        }
        return
    }
    if (open && tail.isNotEmpty()) Output(tail)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (r.state == RunState.RUNNING) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            var tick by remember { mutableIntStateOf(0) }
            LaunchedEffect(r.id) { while (true) { delay(1000); tick++ } }
            Text(tick.let { "%.0f s".format(r.seconds) }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            SmallButton("Stop") { state.runs.stop(r.id) }
        } else {
            var full by remember { mutableStateOf(false) }
            if (full) FullText(r.command.lineSequence().first(), remember(r.id) { state.runs.log(r.id).takeIf { it.exists() }?.readText()?.takeLast(200_000).orEmpty() }, fromEnd = true) { full = false }
            val ok = r.state == RunState.EXITED && r.exit == 0
            val label = when (r.state) {
                RunState.EXITED -> if (ok) "Done" else "Failed with exit code ${r.exit}"
                RunState.STOPPED -> "Stopped"
                RunState.LOST -> "Interrupted: the app closed while it ran"
                else -> ""
            }
            Text(
                label + if (r.ended > r.started) "  %.1f s".format(r.seconds) else "",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium,
                color = if (ok) c.primary else c.error,
            )
            if (r.lines > 8) IconBtn(Icons.fullscreen, "Show the whole output", c.onSurfaceVariant, 18) { full = true }
            if (!open && tail.isNotEmpty()) TextButton({ open = true }) { Text("Show output") }
        }
    }
    if (r.state == RunState.RUNNING) InputRow { state.runs.input(r.id, it) }
}

/** Answers for a command that asks something: "y", a name, a password prompt. */
@Composable
fun InputRow(hint: String = "Type into the command", onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(c.surfaceContainerHigh).padding(10.dp)) {
            if (text.isEmpty()) Text(hint, style = Mono, color = c.onSurfaceVariant)
            BasicTextField(
                text, { text = it }, Modifier.fillMaxWidth(),
                textStyle = Mono.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary), singleLine = true,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend(text); text = "" }),
            )
        }
        Spacer(Modifier.width(8.dp))
        SmallButton("Send") { onSend(text); text = "" }
    }
}

@Composable
fun ToolCard(t: Item.Tool) {
    var open by rememberSaveable(t.id) { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (t.done) Text(if (t.error) "!" else "✓", color = if (t.error) c.error else c.primary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(20.dp))
            else Box(Modifier.width(20.dp)) { CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp) }
            Text(t.title, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis)
        }
        if (open) {
            Column(Modifier.padding(start = 20.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (t.detail.isNotBlank()) CardBox { Code(t.detail, 240, command = true) }
                if (t.output.isNotBlank()) CardBox { Output(t.output.trimEnd(), 240) }
            }
        }
    }
}

@Composable
fun AskCard(chat: Chat, a: Item.Ask) {
    val c = MaterialTheme.colorScheme
    if (a.questions.isNotEmpty()) {
        QuestionCard(chat, a)
        return
    }
    val plan = a.tool == "ExitPlanMode"
    val phone = a.tool == Chat.PHONE
    CardBox(accent = a.answer.isEmpty()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (plan) "Go ahead with this plan?" else if (phone) "Let it control the phone?" else "Allow this?", style = MaterialTheme.typography.titleSmall)
            if (!phone) Text(a.title, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        }
        if (a.detail.isNotBlank()) {
            if (plan) Column(Modifier.padding(horizontal = 12.dp)) { Markdown(null, "plan", a.detail) }
            else Diff(a.detail, a.tool == "Edit")
        }
        // What it does is the command. What the agent says it does comes after, as the agent's words.
        if (phone && a.title.isNotBlank()) Text("It says: " + a.title, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        if (a.answer.isEmpty()) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton(if (plan) "Go ahead" else "Allow", filled = true) { chat.answer(a, Answer.Allow, if (plan) "Approved" else "Allowed") }
                if (a.canAllowSession && phone && chat.meta.mode == FULL) SmallButton("Stop asking") { chat.answer(a, Answer.AllowSession, "Allowed, with what follows in chats with full access") }
                else if (a.canAllowSession && phone) SmallButton("For 30 min") { chat.answer(a, Answer.AllowSession, "Allowed, with what follows for 30 minutes") }
                else if (a.canAllowSession && !plan) SmallButton("Always here") { chat.answer(a, Answer.AllowSession, "Allowed for this chat") }
                SmallButton(if (plan) "Not yet" else "Deny") { chat.answer(a, Answer.Deny("The user declined this."), "Denied") }
            }
        } else {
            Text(a.answer, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun Diff(text: String, colored: Boolean) {
    val c = MaterialTheme.colorScheme
    if (!colored) {
        Code(text, 260, command = true)
        return
    }
    val scroll = rememberScrollState()
    Column(Modifier.heightIn(max = 260.dp).verticalScroll(scroll).padding(12.dp)) {
        for (l in text.lines()) {
            Text(visible(l), style = Mono, color = if (l.startsWith("+")) c.primary else if (l.startsWith("-")) c.error else c.onSurface)
        }
    }
    More(scroll)
}

@Composable
private fun QuestionCard(chat: Chat, a: Item.Ask) {
    val c = MaterialTheme.colorScheme
    val picked = remember(a.id) { androidx.compose.runtime.mutableStateMapOf<String, Set<String>>() }
    CardBox(accent = a.answer.isEmpty()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (q in a.questions) {
                Text(q.text, style = MaterialTheme.typography.titleSmall)
                for ((label, hint) in q.options) {
                    val on = label in picked[q.text].orEmpty()
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .background(if (on) c.primaryContainer else c.surfaceContainerHigh)
                            .clickable(enabled = a.answer.isEmpty()) {
                                val cur = picked[q.text].orEmpty()
                                picked[q.text] = if (q.multi) (if (on) cur - label else cur + label) else setOf(label)
                                if (!q.multi && a.questions.size == 1) send(chat, a, picked)
                            }.padding(10.dp),
                    ) {
                        Text(label, style = MaterialTheme.typography.bodyMedium, color = if (on) c.onPrimaryContainer else c.onSurface)
                        if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    }
                }
            }
            if (a.answer.isEmpty()) {
                if (a.questions.size > 1 || a.questions.any { it.multi }) {
                    SmallButton("Answer", filled = true, enabled = a.questions.all { picked[it.text].orEmpty().isNotEmpty() }) { send(chat, a, picked) }
                }
                Text("Or just type your answer below.", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            } else {
                Text(a.answer, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
        }
    }
}

private fun send(chat: Chat, a: Item.Ask, picked: Map<String, Set<String>>) {
    val by = a.questions.associate { it.text to picked[it.text].orEmpty().joinToString(", ") }
    chat.answer(a, Answer.Choices(by), by.values.joinToString(" · "))
}
