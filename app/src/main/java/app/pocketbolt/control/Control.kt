package app.pocketbolt.control

import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyCharacterMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What the app knows of phone control: whether there are [Hands] and a [Main], and how long agents may use them unasked. */
object Control {
    /** The accessibility service, while the person has it turned on. */
    var hands by mutableStateOf<Hands?>(null)
        private set

    internal fun handsAre(h: Hands?) {
        hands = h
        if (!any) reset() else if (kept && !full) putFull(true)
        changed()
    }

    /** Set by the app: something came or went. */
    internal var changed: () -> Unit = {}

    /** [full] has been sealed by the person ([Keep]), and is not over when this process is. */
    var kept by mutableStateOf(false)
        private set

    internal fun keep(v: Boolean) {
        kept = v
        if (v && any && !full) putFull(true)
    }

    /** An agent can do something on the phone. */
    val any: Boolean get() = on || hands != null

    /** When an agent last touched or ran something ([SystemClock.elapsedRealtime]). */
    @Volatile private var touched = -TOUCH_MS

    internal fun touching() {
        touched = SystemClock.elapsedRealtime()
    }

    /** So recently that what was pressed may have been pressed by it. */
    val touchedJustNow: Boolean get() = SystemClock.elapsedRealtime() - touched < TOUCH_MS

    /** Android gives whatever is injected this device id, whatever it claims to be. */
    internal fun injected(device: Int) = any && device == KeyCharacterMap.VIRTUAL_KEYBOARD

    private fun reset() {
        until = 0
        full = false
    }

    /** A process with adb's rights is there for the asking. */
    var on by mutableStateOf(false)
        private set

    /** Until when ([SystemClock.elapsedRealtime]) agents need not ask. In memory only: no file an agent could write decides this. */
    private var until by mutableLongStateOf(0L)

    /**
     * Chats with full access need not ask: the person said so on a card. Kept in memory, and by
     * [Main] if there is one, because the app's own files are within an agent's reach.
     */
    var full by mutableStateOf(false)
        private set

    fun putFull(v: Boolean) {
        full = v
        remote?.let { tell(it, Wire.SET_FULL, if (v) 1 else 0) }
    }

    /** Its end is how [Main] learns that the app is gone. */
    val alive = Binder()

    @Volatile private var remote: IBinder? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    val free: Boolean get() = any && SystemClock.elapsedRealtime() < until

    /** By the clock on the wall, for showing. */
    val freeUntil: Long get() = System.currentTimeMillis() + (until - SystemClock.elapsedRealtime())

    fun grant(ms: Long = GRANT_MS) {
        until = SystemClock.elapsedRealtime() + ms
    }

    fun askAgain() {
        until = 0
    }

    /** [askAgain], in every chat. */
    fun askAgainEverywhere() {
        kept = false
        askAgain()
        putFull(false)
    }

    /** From [ControlProvider], on a binder thread. */
    fun attach(b: IBinder, full: Boolean) {
        val old = remote
        if (old === b) return
        remote = b
        try {
            b.linkToDeath({ if (remote === b) gone() }, 0)
        } catch (_: Exception) {
            return gone()
        }
        if (old != null) tell(old, Wire.QUIT)
        main.post {
            on = remote != null
            if (full) this.full = true else if (this.full || kept) putFull(true)
            changed()
        }
    }

    private fun gone() {
        remote = null
        main.post {
            on = false
            if (!any) reset()
            changed()
        }
    }

    /** Ends it: from here on only adb can bring it back. */
    fun turnOff() {
        remote?.let { tell(it, Wire.QUIT) }
        gone()
    }

    fun kill() {
        remote?.let { tell(it, Wire.KILL) }
    }

    private fun tell(b: IBinder, what: Int, arg: Int = 0) {
        val d = Parcel.obtain()
        try {
            d.writeInterfaceToken(Wire.NAME)
            d.writeInt(arg)
            b.transact(what, d, null, IBinder.FLAG_ONEWAY)
        } catch (_: Exception) {
        } finally {
            d.recycle()
        }
    }

    class Result(val code: Int, val out: ByteArray, val more: Long, val late: Boolean) {
        val text: String
            get() = String(out, Charsets.UTF_8) + (if (more > 0) "\n[$more more bytes are not shown]" else "") + (if (late) "\n[stopped: it took too long]" else "")
    }

    /** Runs one command with adb's rights. Whoever calls this has asked the person. */
    suspend fun exec(command: String, limitMs: Long, max: Int = 1 shl 18): Result = suspendCancellableCoroutine { c ->
        c.invokeOnCancellation { kill() }
        thread(name = "control", isDaemon = true) {
            runCatching { execNow(command, limitMs, max) }.fold({ c.resume(it) }, { c.resumeWithException(it) })
        }
    }

    private fun execNow(command: String, limitMs: Long, max: Int): Result {
        val b = remote ?: throw IOException("Phone control is off.")
        val d = Parcel.obtain()
        val r = Parcel.obtain()
        val out: ParcelFileDescriptor
        val end: ParcelFileDescriptor
        try {
            d.writeInterfaceToken(Wire.NAME)
            d.writeString(command)
            d.writeLong(limitMs)
            b.transact(Wire.EXEC, d, r, 0)
            r.readException()
            out = r.readFileDescriptor()
            end = r.readFileDescriptor()
        } finally {
            d.recycle()
            r.recycle()
        }
        val kept = ByteArrayOutputStream()
        var more = 0L
        ParcelFileDescriptor.AutoCloseInputStream(out).use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                val keep = minOf(n, max - kept.size())
                kept.write(buf, 0, keep)
                more += n - keep
            }
        }
        val said = ParcelFileDescriptor.AutoCloseInputStream(end).use { it.readBytes().toString(Charsets.UTF_8) }
        // No word at all: the process on the other side ended before the command did.
        if (said.isEmpty()) throw IOException("Phone control was turned off while this ran.")
        return Result(said.toIntOrNull() ?: 124, kept.toByteArray(), more, said == Wire.LATE)
    }

    private const val TOUCH_MS = 1_000L
    const val GRANT_MS = 30 * 60_000L
}

/**
 * Asked about every time, also while agents need not ask: what Android cannot take back, what
 * costs money or speaks to other people, and what would widen an agent's own rights. It guards
 * against a slip, not against a command written to get past it.
 */
internal object Grave {
    fun test(command: String): Boolean = WORDS.containsMatchIn(command)

    private val WORDS = Regex(
        listOf(
            // cannot be taken back
            "uninstall\\S*", "clear\\S*", "wipe\\S*", "format", "factory\\S*", "reboot", "shutdown", "recovery", "rm", "rmdir", "unlink", "truncate", "shred",
            "dd", "mkfs\\S*", "find", "sm", "bmgr", "backup", "restore", "trim-caches", "delete",
            // other people, other people's money, other people's data
            "tel", "sms\\S*", "isms", "mms\\S*", "call\\S*", "telecom", "content", "service", "email", "mailto",
            // wider rights
            "install\\S*", "grant\\S*", "role", "dpm", "device_policy", "locksettings", "su", "app_process\\S*", "accessibility\\S*", "enabled_\\w+", "default_input_method",
            "\\w*verifier\\w*", "\\w*adb\\w*", "account", "user", "pocketbolt\\w*",
            // hidden commands
            "base64", "eval", "xxd", "printf",
        ).joinToString("|", "(?<![\\w-])(?:", ")(?![\\w-])"),
        RegexOption.IGNORE_CASE,
    )
}

/** Only looks, at things that are nobody's secret: goes ahead without asking, unless the chat is one that asks before each step. */
internal object Lookup {
    fun test(command: String): Boolean = LOOK.matches(command)

    private const val WORDS = "(?: +[\\w.:/=@,-]+)*"
    private val LOOK = Regex(
        "(?:" + listOf(
            "getprop(?: +[\\w.]+)?", "pm +(?:list|path|dump|get-\\w+)$WORDS", "cmd +package +(?:list|path|dump|query-\\w+|resolve-activity)$WORDS",
            "dumpsys +(?:package|battery|batterystats|diskstats|meminfo|cpuinfo|deviceidle|usb|display|thermalservice)$WORDS",
            "(?:cmd +)?appops +get$WORDS", "settings +(?:get|list)$WORDS", "wm +(?:size|density)", "am +get-\\w+$WORDS", "df$WORDS", "ps$WORDS", "top(?: +-b)? +-n *1", "uptime", "id", "date", "getenforce",
        ).joinToString("|") + ")(?: 2>(?:/dev/null|&1))?(?: *\\| *(?:grep|head|tail|wc|sort|uniq|cut)(?: +(?:[\\w.:/=@,-]+|'[\\w .:/=@,|*^-]*'|\"[\\w .:/=@,|*^-]*\"))*)*",
    )
}
