package app.pocketbolt.ui

import android.content.Intent
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.pocketbolt.BuildConfig
import app.pocketbolt.control.Control
import app.pocketbolt.control.Main
import kotlinx.coroutines.delay
import java.util.Date

/** What a person types at a computer. In single quotes: the part in brackets is for the phone's shell, not the computer's. */
val CONTROL_COMMAND = "adb shell 'CLASSPATH=$(pm path ${BuildConfig.APPLICATION_ID} | cut -d: -f2) app_process / ${Main::class.java.name}'"

/** In Settings: whether agents can have adb's rights, and how to give and take them. */
@Composable
fun PhoneControl() {
    val ctx = LocalContext.current
    var how by remember { mutableStateOf(false) }
    // The half hour runs out without anything else happening.
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(5000); tick++ } }
    val free = tick.let { Control.free }
    Section("Phone control") {
        if (!Control.on) {
            Setting("Not running", "Agents cannot change Android's settings, see the screen or use other apps until you start it. Once after each restart of the phone", good = false) {
                SmallButton("Start", filled = true) { how = true }
            }
        } else {
            Setting(
                "On",
                if (free) "Agents need not ask until ${DateFormat.getTimeFormat(ctx).format(Date(Control.freeUntil))}"
                else if (Control.full) "Agents with full access need not ask. Others ask you before they change something or look at the screen"
                else "Agents ask you before they change something or look at the screen",
                good = !free && !Control.full,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (free || Control.full) SmallButton("Ask again", filled = true) { Control.askAgainEverywhere() }
                    SmallButton("Turn off") { Control.turnOff() }
                }
            }
        }
    }
    if (how && !Control.on) HowToStart { how = false }
}

@Composable
fun HowToStart(onClose: () -> Unit) {
    val ctx = LocalContext.current
    Sheet("Start phone control", onClose) {
        val c = MaterialTheme.colorScheme
        @Composable
        fun say(s: String) = Text(s, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            say("Lets agents do what a computer with adb can do: remove and stop apps, change settings and permissions, read the screen, and tap in other apps.")
            say("They ask before they change something or look at the screen, unless you let them go ahead. An agent that has been misled, for instance by a web page or a message on the screen, could misuse it. Whatever it reads goes to the agent's maker.")
            Text("1. On the phone", style = MaterialTheme.typography.titleSmall)
            say("Turn on USB debugging in Developer options. Xiaomi, Redmi and POCO phones need \"USB debugging (Security settings)\" as well, for tapping and for changing permissions.")
            SmallButton("Developer options") {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                } catch (_: Exception) {
                    ctx.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                }
            }
            Text("2. On a computer with adb", style = MaterialTheme.typography.titleSmall)
            say("Plug the phone in and run this, in PowerShell or any Unix shell:")
            CardBox { Code(CONTROL_COMMAND, command = true) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Copy") { copy(ctx, CONTROL_COMMAND) }
                SmallButton("Send it to the computer") { shareText(ctx, CONTROL_COMMAND) }
            }
            say("Then unplug it. It stays on until the phone restarts, also over updates of Pocketbolt, and needs no Wi-Fi. Leave USB debugging on, and the USB mode on charging only: if Android restarts its adb service, phone control ends with it. Android gives these rights to nobody who does not come through adb, so this step cannot be skipped.")
        }
    }
}
