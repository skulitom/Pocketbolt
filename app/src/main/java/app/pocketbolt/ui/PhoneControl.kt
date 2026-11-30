package app.pocketbolt.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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

/** In Settings: what agents can do with the phone, and how to give and take it. */
@Composable
fun PhoneControl() {
    val ctx = LocalContext.current
    var turnOn by remember { mutableStateOf(false) }
    var deeper by remember { mutableStateOf(false) }
    // The half hour runs out without anything else happening.
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(5000); tick++ } }
    val free = tick.let { Control.free }
    val asks = if (free) "Agents need not ask until ${DateFormat.getTimeFormat(ctx).format(Date(Control.freeUntil))}"
    else if (Control.full) "Agents with full access need not ask, the others do" else "Agents ask you first"
    Section("Phone control") {
        val h = Control.hands
        Setting(
            "Use the phone",
            if (h != null) "On: agents can read the screen, change settings and use other apps. $asks" else "Off: agents cannot see the screen, change settings or use other apps. Turn it on here, no computer needed",
            good = h != null && !free && !Control.full,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (Control.any && (free || Control.full)) SmallButton("Ask again", filled = true) { Control.askAgainEverywhere() }
                if (h == null) SmallButton("Turn on", filled = true) { turnOn = true } else SmallButton("Turn off") { h.disableSelf() }
            }
        }
        Setting("adb rights (optional)", if (Control.on) "On until the phone restarts. $asks" else "For the few things that have no button, such as removing built-in apps. Needs a computer") {
            if (Control.on) SmallButton("Turn off") { Control.turnOff() } else SmallButton("How") { deeper = true }
        }
    }
    if (turnOn && Control.hands == null) HowToTurnOn { turnOn = false }
    if (deeper && !Control.on) HowToGoDeeper { deeper = false }
}

@Composable
private fun Say(s: String) = Text(s, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Head(s: String) = Text(s, style = MaterialTheme.typography.titleSmall)

@Composable
fun HowToTurnOn(onClose: () -> Unit) {
    val ctx = LocalContext.current
    Sheet("Turn on phone control", onClose) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Say("Lets agents read the screen, tap, swipe and type, as you would, to change settings and use apps for you. Done on the phone, once; it stays on when the phone restarts.")
            Head("1. Turn on Pocketbolt")
            Say("In the accessibility settings, open Downloaded apps (or Installed services), then Pocketbolt, and switch it on.")
            SmallButton("Open accessibility settings", filled = true) { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            Head("2. Only if Android says the setting is restricted")
            Say("Android is careful with apps that are not from a store. Open App info, then the menu ⋮ at the top right, then Allow restricted settings. Then do step 1 again.")
            SmallButton("App info") { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
            Head("Good to know")
            Say("Agents ask before they look or touch, unless you let them go ahead, and a strip at the top of the screen shows when one is at work, with Stop. They cannot type into password fields or press Pocketbolt's own buttons, and deleting, sending, paying and granting rights are asked about every time.")
            Say("An agent that has been misled, for instance by a web page or a message on the screen, could misuse this. What it reads goes to the agent's maker. Some banking apps refuse to run while an app like this is on. On Xiaomi, Redmi and POCO phones, allow Autostart for Pocketbolt, or it may be off after a restart.")
        }
    }
}

@Composable
fun HowToGoDeeper(onClose: () -> Unit) {
    val ctx = LocalContext.current
    Sheet("adb rights", onClose) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Say("An optional extra, for what Android's settings have no button for, such as removing built-in apps. Android gives these rights only through adb, so it takes a computer, once after each restart of the phone.")
            Head("1. On the phone")
            Say("Turn on USB debugging in Developer options. Xiaomi, Redmi and POCO phones need \"USB debugging (Security settings)\" as well, for changing permissions.")
            SmallButton("Developer options") {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    ctx.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                }
            }
            Head("2. On a computer with adb")
            Say("Plug the phone in and run this, in PowerShell or any Unix shell:")
            CardBox { Code(CONTROL_COMMAND, command = true) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Copy") { copy(ctx, CONTROL_COMMAND) }
                SmallButton("Send it to the computer") { shareText(ctx, CONTROL_COMMAND) }
            }
            Say("Then unplug it. It stays on until the phone restarts, also over updates of Pocketbolt, and needs no Wi-Fi. Leave USB debugging on, and the USB mode on charging only: if Android restarts its adb service, this ends with it.")
        }
    }
}
