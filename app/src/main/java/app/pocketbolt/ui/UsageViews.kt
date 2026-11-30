package app.pocketbolt.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketbolt.Agent
import app.pocketbolt.AppState
import app.pocketbolt.Usage
import app.pocketbolt.UsageWidget
import app.pocketbolt.engine.Limit
import app.pocketbolt.engine.Say
import kotlinx.coroutines.delay

/** The present, moving on by itself: countdowns, and windows that start anew. */
@Composable
private fun now(): Long {
    var t by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(20_000); t = System.currentTimeMillis() } }
    return t
}

@Composable
private fun colorOf(left: Double): Color = when (Say.level(left)) {
    0 -> MaterialTheme.colorScheme.primary
    1 -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.error
}

/** Full is whole, as with a battery. */
@Composable
private fun Meter(left: Double, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    Box(modifier.clip(CircleShape).background(c.outlineVariant)) {
        if (left > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(left.toFloat().coerceIn(0.02f, 1f)).clip(CircleShape).background(colorOf(left)))
    }
}

/** " · 50%" for a name that stands before it; empty if it is not known. */
internal fun leftOf(a: Agent): String = System.currentTimeMillis().let { t -> a.limits?.tightest(t, a.usualModel)?.let { " · " + Say.percent(it.left(t)) }.orEmpty() }

/** Beside the agent's name, over a chat. */
@Composable
fun UsageTag(l: Limit?) {
    val left = (l ?: return).left(now())
    Row(Modifier.clearAndSetSemantics { contentDescription = "${Say.percent(left)} left" }, verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(8.dp))
        Meter(left, Modifier.width(26.dp).height(5.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            "${Say.percent(left)} left", style = MaterialTheme.typography.bodySmall, maxLines = 1,
            color = if (Say.level(left) == 0) MaterialTheme.colorScheme.onSurfaceVariant else colorOf(left),
        )
    }
}

/** An agent's limits, one line each. Those that do not count for [model] step back. */
@Composable
fun UsageRows(a: Agent, model: String? = null) {
    val c = MaterialTheme.colorScheme
    val t = now()
    val l = a.limits ?: return
    val count = if (model == null) l.all else l.of(model)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (x in l.all) {
            val left = x.left(t)
            Row(Modifier.fillMaxWidth().heightIn(min = 28.dp).alpha(if (x in count) 1f else 0.45f), verticalAlignment = Alignment.CenterVertically) {
                Text(Say.name(x), Modifier.weight(10f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Meter(left, Modifier.weight(6f).height(6.dp))
                Text(Say.percent(left), Modifier.width(44.dp), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, color = if (Say.level(left) == 0) c.onSurface else colorOf(left))
                Text(Say.at(x.resets, t).takeIf { x.resets > t }.orEmpty(), Modifier.width(74.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, color = c.onSurfaceVariant, maxLines = 1)
            }
        }
        for (n in l.notes) Text(n, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
    }
}

/** At the foot of the list of chats: each agent's 5 hours and week. */
@Composable
fun UsageGlance(state: AppState, onOpen: () -> Unit) {
    val t = now()
    val known = state.usage.agents.mapNotNull { a -> a.limits?.windows(t, a.usualModel)?.takeIf { it.isNotEmpty() }?.let { a to it } }
    if (known.isEmpty()) return
    val two = known.any { it.second.size > 1 }
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Usage left", onClick = onOpen).padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
        for ((a, l) in known) Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(a.spec.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The short window and the long one stand in columns of their own, whichever of them an agent has.
            val long = l.last()
            val short = l.first().takeIf { it !== long }
            if (two) Cell(short, t)
            Cell(long, t)
        }
    }
}

@Composable
private fun Cell(l: Limit?, t: Long) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.padding(start = 10.dp).width(88.dp), verticalAlignment = Alignment.CenterVertically) {
        if (l == null) return@Row
        val left = l.left(t)
        Text(l.short, Modifier.width(22.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1)
        Meter(left, Modifier.width(26.dp).height(5.dp))
        Text(Say.percent(left), Modifier.width(40.dp), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, color = if (Say.level(left) == 0) c.onSurface else colorOf(left))
    }
}

/** Every limit of every plan, and where else to show them. */
@Composable
fun UsageScreen(state: AppState, onSetup: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val t = now()
    val u = state.usage
    LaunchedEffect(Unit) { u.refreshAll(2 * Usage.MINUTE) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "What each agent's own CLI reports, for your whole account: what you use on a computer counts too. Asking costs nothing.",
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
        )
        for (a in state.agents) if (a.installed) AgentUsage(a, t, onSetup)
        SmallButton("Ask again", icon = Icons.refresh, enabled = state.agents.none { it.asking }) { u.refreshAll(10_000) }
        Section("Also show it") {
            Setting("On the home screen", "A widget. If the button does nothing, hold an empty spot of the home screen and look for Pocketbolt under Widgets") {
                SmallButton("Add") {
                    if (!UsageWidget.canPin(ctx) || UsageWidget.pin(ctx) != true) Toast.makeText(ctx, "Your home screen app does not take it from here. Hold an empty spot of it, then Widgets.", Toast.LENGTH_LONG).show()
                }
            }
            Toggle("In the notifications", if (state.canNotify) "Stays there, and opens this page" else "Notifications are off for Pocketbolt: allow them in Settings first", u.pinned, u::putPinned)
            Toggle("Warn me when little is left", "At 20%, at 5%, and when it is used up", u.warn, u::putWarn)
        }
        Text(
            "With the widget or the notification on, Pocketbolt asks once an hour while it is closed, unless the battery is low or being saved.",
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
        )
    }
}

@Composable
private fun AgentUsage(a: Agent, t: Long, onSetup: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val l = a.limits
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surfaceContainerLow).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.spec.label, style = MaterialTheme.typography.titleMedium)
            if (l != null && l.plan.isNotEmpty()) Text(l.plan, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall, color = c.primary)
            Spacer(Modifier.weight(1f))
            if (a.asking) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
            else if (l != null) Text(Say.at(l.at, t), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
        when {
            a.signedIn == false -> {
                Text("Not signed in.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                SmallButton("Sign in", onClick = onSetup)
            }
            l == null -> Text(
                if (a.silent) "${a.spec.label} did not say. It may be offline, or too old: try Ask again, or Update in Settings." else "Asking ${a.spec.label}. The first time can take a minute.",
                style = MaterialTheme.typography.bodyMedium, color = if (a.silent) c.secondary else c.onSurfaceVariant,
            )
            else -> {
                var group: String? = null
                for (x in l.all) {
                    // Models that share several windows stand together under one name.
                    if (x.models.size > 1 && x.group != group) {
                        Column {
                            Text(x.group, style = MaterialTheme.typography.titleSmall)
                            Text(x.models.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                        }
                        group = x.group
                    }
                    LimitView(x, l.at, t, if (x.models.size > 1) x.window else Say.name(x))
                }
                if (l.all.isNotEmpty() && l.all.none { it.minutes == 300 }) Text("${a.spec.label} reports no 5-hour limit right now.", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                if (l.all.isEmpty() && l.notes.isEmpty()) Text("${a.spec.label} reports no limits for this account.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                for (n in l.notes) Text(n, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                if (a.silent) Text("It did not answer just now. This is what it said before.", style = MaterialTheme.typography.bodySmall, color = c.secondary)
            }
        }
    }
}

@Composable
private fun LimitView(x: Limit, asked: Long, t: Long, name: String) {
    val c = MaterialTheme.colorScheme
    val left = x.left(t)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("${Say.percent(left)} left", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = if (Say.level(left) == 0) c.onSurface else colorOf(left))
        }
        Meter(left, Modifier.fillMaxWidth().height(8.dp))
        val until = Say.until(x.resets, t)
        val end = if (x.resets in 1..t) 0 else x.runsOut(asked)
        val says = listOfNotNull(
            when {
                x.resets in 1..t -> "Started anew ${Say.at(x.resets, t)}"
                until.isEmpty() -> if (left >= 1) "Not used yet" else null
                until.startsWith("in ") -> "Resets $until (${Say.clock(x.resets)})"
                else -> "Resets $until"
            },
            if (end > t) "at this pace it runs out ${Say.at(end, t)}" else null,
        )
        if (says.isNotEmpty()) Text(says.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = if (end > t && end - t < x.minutes * 60_000L / 5) c.secondary else c.onSurfaceVariant)
    }
}
