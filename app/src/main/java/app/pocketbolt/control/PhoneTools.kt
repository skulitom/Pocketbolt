package app.pocketbolt.control

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.pocketbolt.AppState
import app.pocketbolt.bridge.Mcp
import app.pocketbolt.bridge.Reply
import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.Engines
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.b
import app.pocketbolt.engine.s
import app.pocketbolt.runs.Report
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/** The tools phone_shell and phone_screen. Every use of adb's rights by an agent passes [allowed]. */
class PhoneTools(private val state: AppState) {
    /** Chats with a command running. */
    private val running = ConcurrentHashMap.newKeySet<String>()

    /** True if something of this chat's was running. */
    fun stop(session: String) = running.remove(session)

    suspend fun shell(session: String, args: JsonObject): Reply {
        val command = args.s("command").orEmpty().trim().removePrefix("adb shell ").trim()
        if (command.isEmpty()) return Reply("command is empty", error = true)
        if (command.length > MAX_COMMAND) return Reply("The command is longer than $MAX_COMMAND characters.", error = true)
        val seconds = Mcp.intArg(args, "seconds", 60).coerceIn(1, 300)
        allowed(session, args.s("why").orEmpty().take(300), command)?.let { return it }
        return use(session) {
            val r = Control.exec(command, seconds * 1000L, MAX_OUTPUT)
            Reply(Report.wrap("Exit code ${r.code}.", r.text.trimEnd()), error = r.code != 0)
        }
    }

    suspend fun screen(session: String, args: JsonObject): Reply {
        val picture = args.b("picture")
        allowed(session, if (picture) "I want to see the screen." else "I want to read what is on the screen.", if (picture) "uiautomator dump; screencap" else "uiautomator dump")?.let { return it }
        return use(session) {
            val r = Control.exec(ScreenText.DUMP, 30_000, 1 shl 20)
            val list = try {
                withContext(Dispatchers.Default) { ScreenText.list(r.text) }
            } catch (_: Exception) {
                null
            }
            val jpeg = if (picture) picture() else null
            val text = list ?: ("The screen's contents cannot be listed right now: " + r.text.trim().take(300).ifEmpty { "no answer" } + ". Moving things on the screen, such as a video, prevent it. Ask for a picture, or try again.")
            Reply(Report.wrap("What is on the screen, with the point to touch for each thing.", text), error = list == null && jpeg == null, jpeg = jpeg)
        }
    }

    private suspend fun use(session: String, block: suspend () -> Reply): Reply {
        running += session
        return try {
            block()
        } catch (e: java.io.IOException) {
            Reply(e.message ?: "Phone control did not answer.", error = true)
        } catch (_: android.os.RemoteException) {
            Reply(OFF, error = true)
        } finally {
            running -= session
        }
    }

    /** Null if it may go ahead, or what to tell the agent instead. */
    private suspend fun allowed(session: String, why: String, command: String): Reply? = withContext(Dispatchers.Main) {
        val chat = state.chats.firstOrNull { it.meta.id == session } ?: return@withContext Reply("That chat no longer exists.", error = true)
        if (!Control.on) return@withContext Reply(OFF, error = true)
        val grave = Grave.test(command)
        val mode = chat.meta.mode
        val full = mode == FULL
        // As with everything else it does: Auto, the default, lets it look around; full access lets it work.
        val goes = Control.free || (full && Control.full) || ((full || mode == Engines[chat.meta.engine].modes.first().id) && Lookup.test(command))
        if (goes && !grave) return@withContext null
        when (val a = chat.askPerson(why, command, canAllowSession = !grave)) {
            is Answer.Allow -> null
            is Answer.AllowSession -> {
                if (full) Control.putFull(true) else Control.grant()
                null
            }
            is Answer.Deny -> Reply(a.reason, error = true)
            is Answer.Choices -> Reply("Not answered.", error = true)
        }
    }

    private suspend fun picture(): ByteArray? = withContext(Dispatchers.Default) {
        val png = Control.exec("screencap -p", 20_000, 16 shl 20).takeIf { it.code == 0 }?.out ?: return@withContext null
        val b = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return@withContext null
        val k = minOf(1f, MAX_SIDE / maxOf(b.width, b.height).toFloat())
        val small = if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true) else b
        ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    companion object {
        private const val MAX_COMMAND = 8_000
        private const val MAX_OUTPUT = 60_000
        private const val MAX_SIDE = 1280f

        const val OFF = "Phone control is not running. Android wants it started by a person, after each restart of the phone. Tell the user it is under Settings, Phone control, in Pocketbolt: " +
            "one command on a computer the phone is plugged into. " +
            "Or offer to open the right page of Android's settings for them, with `phone settings ...`, where they tap it themselves. " +
            "Let them choose. Do not pair adb yourself or look for another way in."
    }
}
