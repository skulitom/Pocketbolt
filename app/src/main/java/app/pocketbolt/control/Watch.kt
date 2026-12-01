package app.pocketbolt.control

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketbolt.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Phone control that the person turned on and that is not there any more, though they did not turn
 * it off: an update, a restart or the phone's own cleaner may take it away. It cannot be put back
 * from here, only they can do that. But they need not find out from an agent that fails.
 *
 * What it keeps in a file is a note of what was there. It decides nothing.
 */
class Watch(private val app: Application, private val scope: CoroutineScope, private val tell: (Lost?) -> Unit) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val me = ComponentName(app, Hands::class.java)

    /** What went off, and why. Null if nothing did, or nobody wants to know. */
    var lost by mutableStateOf<Lost?>(null)
        private set

    private var looking: Job? = null

    /** What was on, and was not turned off by the person. */
    private val had get() = prefs.getString("control", "")!!

    /** [Hands] have been there since this process started. */
    private var here = false

    private fun note(what: String) = prefs.edit().putString("control", what).putLong("controlSince", System.currentTimeMillis())
        .putInt("controlVersion", BuildConfig.VERSION_CODE).putInt("controlBoot", boots()).apply()

    private fun boots() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** [Control] has something it did not have, or has lost it. */
    internal fun changed() {
        // What stays on by itself is what counts. adb's rights are the extra.
        if (Control.hands != null) {
            here = true
            note(HANDS)
        } else if (Control.on && had != HANDS) note(ADB)
        look(if (Control.hands != null) 0 else 1_500)
    }

    /** For the first time with this: whoever was asked about it must have had it. */
    internal fun begin(everAsked: Boolean) {
        if (!prefs.contains("control")) prefs.edit().putString("control", if (everAsked) HANDS else "").apply()
        look()
    }

    /** Also when the app comes to the screen. */
    fun look(afterMs: Long = 0) {
        looking?.cancel()
        looking = scope.launch {
            delay(afterMs)
            // After an update or a restart Android takes a while to bring the service back.
            while (Control.hands == null && listed() && SystemClock.elapsedRealtime() - STARTED < START_MS) delay(500)
            // It went off before Pocketbolt's eyes: most likely in Android's settings, by the person.
            if (here && Control.hands == null && had == HANDS && !listed()) note(OFF)
            lost = find()
            tell(lost?.takeIf { it.why != Why.SETTINGS })
        }
    }

    private fun find(): Lost? = when {
        Control.hands != null -> null
        listed() -> Lost(HANDS, stuck = true, why(), since)
        had == HANDS -> Lost(HANDS, stuck = false, why(), since)
        had == OFF -> Lost(HANDS, stuck = false, Why.SETTINGS, since)
        had == ADB && !Control.on -> Lost(ADB, stuck = false, if (since > 0 && restarted) Why.RESTART else Why.UNKNOWN, since)
        else -> null
    }

    /** The person turned it off, or wants it left off. */
    fun leaveOff() {
        note("")
        look()
    }

    /** The same for adb's rights, which may have been all there was. */
    fun adbOff() {
        if (had == ADB) leaveOff()
    }

    /** Not now: the settings go on saying it. */
    var hidden by mutableStateOf(false)

    /** Offered when "Stop asking" was chosen, until the person says no. */
    var offerKeep by mutableStateOf(!prefs.getBoolean("keepNo", false))
        private set

    fun noKeep(no: Boolean) {
        offerKeep = !no
        prefs.edit().putBoolean("keepNo", no).apply()
    }

    /** Whether Android's settings have it on. */
    fun listed(): Boolean = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        .split(':').any { ComponentName.unflattenFromString(it) == me }

    private val since get() = prefs.getLong("controlSince", 0)
    private val restarted get() = boots() != prefs.getInt("controlBoot", 0)

    private fun why(): Why {
        if (since == 0L) return Why.UNKNOWN
        // The first end after it was last there: later ones are not what took it away.
        val end = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, 0, 16)
            .filter { it.processName == app.packageName && it.timestamp >= since }.minByOrNull { it.timestamp }
        return Why.of(end?.reason, end?.description.orEmpty(), updated = prefs.getInt("controlVersion", 0) != BuildConfig.VERSION_CODE, restarted = restarted)
    }

    companion object {
        const val HANDS = "hands"
        const val ADB = "adb"
        private const val OFF = "off"
        private val STARTED = SystemClock.elapsedRealtime()
        private const val START_MS = 20_000L

        /** Whose phones have a switch of their own for what may start by itself. */
        val xiaomi = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)
    }
}

/** What took phone control away. */
enum class Why(val words: String) {
    UPDATE("when Pocketbolt was updated"),
    RESTART("when the phone restarted"),
    STOPPED("when the phone stopped Pocketbolt, as it does with apps that are swiped away or cleaned up"),
    MEMORY("when the phone ended Pocketbolt to free memory"),
    CRASH("when Pocketbolt crashed"),
    SETTINGS("in Android's settings, or by the phone"),
    UNKNOWN("");

    companion object {
        /** From Android's record of how the app's process ended, if there is one. */
        fun of(reason: Int?, description: String, updated: Boolean, restarted: Boolean): Why = when {
            // Android 14 has a reason for it. Before, it is only said in words.
            reason == PACKAGE_UPDATED || "installPackage" in description -> UPDATE
            reason == ApplicationExitInfo.REASON_USER_REQUESTED || reason == ApplicationExitInfo.REASON_USER_STOPPED || CLEANER.containsMatchIn(description) -> STOPPED
            reason == ApplicationExitInfo.REASON_LOW_MEMORY || reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> MEMORY
            reason == ApplicationExitInfo.REASON_CRASH || reason == ApplicationExitInfo.REASON_CRASH_NATIVE || reason == ApplicationExitInfo.REASON_ANR -> CRASH
            restarted -> RESTART
            updated -> UPDATE
            else -> UNKNOWN
        }

        private const val PACKAGE_UPDATED = 16

        /** What the phone makers' task killers call what they do. */
        private val CLEANER = Regex("clean|swipe|force.?stop|stop app|power.?saver", RegexOption.IGNORE_CASE)
    }
}

/** [what] went off, some time after [since]. [stuck]: Android's settings still have it on. */
class Lost(val what: String, val stuck: Boolean, val why: Why, val since: Long) {
    val title get() = if (stuck) "Phone control is stuck" else "Phone control is off"
    val text: String
        get() {
            val because = if (why.words.isEmpty()) "" else " " + why.words
            return when {
                stuck -> "Android has it switched on, but did not start it again$because. Switch it off and on."
                what == Watch.ADB -> "It was started from a computer, and ended${because.ifEmpty { " when Android restarted its adb service" }}. Turned on here on the phone, it stays on."
                why == Why.SETTINGS -> "It was turned off$because."
                else -> "It was on, but went off$because."
            }
        }
}
