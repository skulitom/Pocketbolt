package app.pocketbolt.control

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import app.pocketbolt.AppState
import app.pocketbolt.bridge.Mcp
import app.pocketbolt.bridge.Phone
import app.pocketbolt.bridge.Reply
import app.pocketbolt.chat.Chat
import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.Engines
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.b
import app.pocketbolt.engine.s
import app.pocketbolt.runs.Report
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/** The tools phone_screen, phone_touch and phone_shell. Every use of the phone by an agent passes [allowed]. */
class PhoneTools(private val state: AppState) {
    /** Chats with a command running. */
    private val running = ConcurrentHashMap.newKeySet<String>()

    /** True if something of this chat's was running. */
    fun stop(session: String) = running.remove(session)

    // ---- the screen, as a person would use it ----------------------------

    suspend fun screen(session: String, args: JsonObject): Reply = withContext(Dispatchers.Main) {
        val picture = args.b("picture")
        val h = Control.hands
        if (h == null && !Control.on) return@withContext Reply(OFF, error = true)
        val asked = allowed(session, "", "Look at the screen" + if (picture) ", with a picture" else "")
        asked.no?.let { return@withContext it }
        if (h == null) return@withContext use(session) { throughShell(picture) }
        shut(h)?.let { return@withContext it }
        // To answer, the person may have come here. What is wanted is what was there before.
        if (asked.asked && state.phone.onScreen) leave()
        show(session, h)
        Reply(text("What is on the screen, with the point to touch for each thing.", h), jpeg = if (picture) h.picture()?.let { jpeg(it) } else null)
    }

    private suspend fun text(head: String, h: Hands): String {
        var list = ""
        // A page that is just opening has nothing on it yet, or half of it.
        for (i in 0 until 10) {
            val now = ScreenText.format(h.windows().map { it.top })
            if (now.isNotEmpty() && now == list) break
            list = now
            if (i < 9) delay(220)
        }
        return Report.wrap(
            head,
            list.ifEmpty { if (state.phone.onScreen) "Only Pocketbolt is on the screen, which you cannot work. Open an app or a settings page, or press home." else "Nothing can be read there. Look again, with a picture." },
            "read from the screen",
        )
    }

    suspend fun touch(session: String, args: JsonObject): Reply = withContext(Dispatchers.Main) {
        val h = Control.hands ?: return@withContext Reply(if (Control.on) "phone_touch needs Phone control to be turned on in Pocketbolt's settings. Until then use phone_shell: input tap, input swipe, input text, input keyevent." else OFF, error = true)
        shut(h)?.let { return@withContext it }
        val why = args.s("why").orEmpty().take(300)
        val x = Mcp.intArg(args, "x", -1)
        val y = Mcp.intArg(args, "y", -1)
        when (val what = args.s("do").orEmpty()) {
            "tap", "long_press" -> {
                val spot = h.spot(x, y) ?: return@withContext Reply("There is nothing to touch at ($x,$y). Look at the screen again.", error = true)
                if (spot.pkg == state.app.packageName) return@withContext Reply(Hands.OWN, error = true)
                if (spot.password && what == "long_press") return@withContext Reply("That is a password field. The user types there, not you.", error = true)
                val name = spot.label.ifEmpty { "a place without a name" }.take(200)
                act(session, h, why, "${if (what == "tap") "Tap" else "Press and hold"} “$name” in ${label(spot.pkg)}", GraveTouch.test(spot.pkg, spot.label, spot.window), { h.spot(x, y) == spot }) {
                    if (h.stroke(x, y, ms = if (what == "tap") 60 else 800)) null else "Android did not let the touch through. Look at the screen again."
                }
            }
            "swipe" -> {
                val x2 = Mcp.intArg(args, "x2", x)
                val y2 = Mcp.intArg(args, "y2", y)
                val spot = h.spot(x, y)
                if (spot == null || x2 < 0 || y2 < 0) return@withContext Reply("swipe needs x, y, x2 and y2 on the screen.", error = true)
                if (spot.pkg == state.app.packageName) return@withContext Reply(Hands.OWN, error = true)
                act(session, h, why, "Swipe in ${label(spot.pkg)}", false, { h.spot(x, y)?.pkg == spot.pkg }) {
                    if (h.stroke(x, y, x2, y2, 350)) null else "Android did not let the swipe through."
                }
            }
            "type" -> {
                val text = args.s("text").orEmpty()
                val field = h.field() ?: return@withContext Reply("No text field has the focus. Tap one first.", error = true)
                val enter = args.b("enter")
                val rights = GraveTouch.test(field.first, "", "")
                act(session, h, why, "Type “${text.take(400)}” into ${field.second} in ${label(field.first)}" + if (enter) ", and press Enter" else "", rights || enter, { h.field() == field }) { h.type(text, enter) }
            }
            "key" -> {
                val key = args.s("key").orEmpty()
                if (key !in Hands.KEYS) return@withContext Reply("key is one of: ${Hands.KEYS.keys.joinToString(", ")}", error = true)
                act(session, h, why, "Press ${key.replace('_', ' ')}", false, { true }) { if (h.key(key)) null else "Android did not take that key." }
            }
            "open" -> {
                val app = args.s("app").orEmpty()
                val pm = state.app.packageManager
                val found = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                val pkg = found.firstOrNull { it.activityInfo.packageName == app }?.activityInfo?.packageName
                    ?: found.filter { it.loadLabel(pm).toString().equals(app, ignoreCase = true) }.singleOrNull()?.activityInfo?.packageName
                    ?: return@withContext Reply("No app that can be opened is called “$app”. `phone apps` lists them.", error = true)
                act(session, h, why, "Open ${label(pkg)}", false, { true }) { go(h, pm.getLaunchIntentForPackage(pkg)) }
            }
            "settings" -> {
                val page = args.s("page").orEmpty().ifEmpty { "main" }
                val pkg = args.s("app").orEmpty()
                val i = Phone.page(page, pkg) ?: return@withContext Reply("page is one of: ${Phone.PAGES.keys.joinToString(", ")}. ${Phone.PER_APP.joinToString(" and ")} need app, a package name.", error = true)
                act(session, h, why, "Open the settings: ${page.replace('-', ' ')}" + if (pkg.isEmpty()) "" else " of ${label(pkg)}", page in RIGHTS, { true }) { go(h, i) }
            }
            else -> Reply("do is one of: tap, long_press, swipe, type, key, open, settings. Not: $what", error = true)
        }
    }

    /** [still]: that what the person was asked about is still what would happen. */
    private suspend fun act(session: String, h: Hands, why: String, detail: String, grave: Boolean, still: () -> Boolean, block: suspend () -> String?): Reply {
        val asked = allowed(session, why, detail, grave)
        asked.no?.let { return it }
        if (asked.asked) {
            if (state.phone.onScreen) leave()
            repeat(10) { if (!still()) delay(200) }
            if (!still()) return Reply("The screen changed while the user was asked. Look at it again.", error = true)
        }
        shut(h)?.let { return it }
        return use(session) {
            show(session, h)
            val bad = block()
            if (bad != null) return@use Reply(bad, error = true)
            delay(SETTLE_MS)
            show(session, h)
            Reply(text("Done. On the screen now:", h))
        }
    }

    private fun go(h: Hands, i: Intent?): String? = try {
        // From the service: Android lets one that is bound like this open things from the background.
        h.startActivity(i!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        null
    } catch (_: Exception) {
        "The phone has no such page, or will not open it."
    }

    /** Back to the app the person was looking at before they came here to answer. */
    private suspend fun leave() {
        state.leave?.invoke()
        delay(700)
    }

    private fun shut(h: Hands): Reply? =
        if (!state.app.getSystemService(PowerManager::class.java).isInteractive || h.locked) Reply("The phone is locked or its screen is off. Ask the user to unlock it, and wait for them.", error = true) else null

    private fun label(pkg: String) = try {
        state.app.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)) }.toString()
    } catch (_: Exception) {
        pkg
    }

    private fun show(session: String, h: Hands) {
        val c = chat(session) ?: return
        if (!state.phone.onScreen) h.overlay.working("${state.agent(c.meta.engine).spec.label} is using the phone") { c.interrupt() }
    }

    // ---- adb's rights ----------------------------------------------------

    suspend fun shell(session: String, args: JsonObject): Reply {
        val command = args.s("command").orEmpty().trim().removePrefix("adb shell ").trim()
        if (command.isEmpty()) return Reply("command is empty", error = true)
        if (command.length > MAX_COMMAND) return Reply("The command is longer than $MAX_COMMAND characters.", error = true)
        if (!Control.on) return Reply(if (Control.hands != null) NO_SHELL else OFF, error = true)
        val seconds = Mcp.intArg(args, "seconds", 60).coerceIn(1, 300)
        allowed(session, args.s("why").orEmpty().take(300), command, Grave.test(command), Lookup.test(command)).no?.let { return it }
        return use(session) {
            Control.touching()
            val r = Control.exec(command, seconds * 1000L, MAX_OUTPUT)
            Control.touching()
            Reply(Report.wrap("Exit code ${r.code}.", r.text.trimEnd()), error = r.code != 0)
        }
    }

    private suspend fun throughShell(picture: Boolean): Reply {
        val r = Control.exec(ScreenText.DUMP, 30_000, 1 shl 20)
        val list = try {
            withContext(Dispatchers.Default) { ScreenText.list(r.text) }
        } catch (_: Exception) {
            null
        }
        val png = if (picture) Control.exec("screencap -p", 20_000, 16 shl 20).takeIf { it.code == 0 }?.out else null
        val jpeg = png?.let { p -> withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(p, 0, p.size) } }?.let { jpeg(it) }
        val text = list ?: ("The screen's contents cannot be listed right now: " + r.text.trim().take(300).ifEmpty { "no answer" } + ". Moving things on the screen, such as a video, prevent it. Ask for a picture, or try again.")
        return Reply(Report.wrap("What is on the screen, with the point to touch for each thing.", text), error = list == null && jpeg == null, jpeg = jpeg)
    }

    // ---- both ------------------------------------------------------------

    private fun chat(session: String): Chat? = state.chats.firstOrNull { it.meta.id == session }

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

    /** [no]: what to tell the agent instead. [asked]: the person was asked, so time has passed. */
    private class Verdict(val no: Reply?, val asked: Boolean)

    /** The one place where it is decided whether an agent may. [detail] is what will happen, never in the agent's words; those are [why]. */
    private suspend fun allowed(session: String, why: String, detail: String, grave: Boolean = false, lookup: Boolean = false): Verdict = withContext(Dispatchers.Main) {
        val chat = chat(session) ?: return@withContext Verdict(Reply("That chat no longer exists.", error = true), false)
        val mode = chat.meta.mode
        val full = mode == FULL
        // As with everything else it does: Auto, the default, lets it look things up; full access lets it work.
        val goes = Control.free || (full && Control.full) || (lookup && (full || mode == Engines[chat.meta.engine].modes.first().id))
        if (goes && !grave) return@withContext Verdict(null, false)
        val a = chat.askPerson(why, detail, canAllowSession = !grave)
        Control.hands?.overlay?.answered()
        if (a is Answer.AllowSession) {
            if (full) Control.putFull(true) else Control.grant()
        }
        Verdict(
            when (a) {
                is Answer.Deny -> Reply(a.reason, error = true)
                is Answer.Choices -> Reply("Not answered.", error = true)
                else -> null
            },
            true,
        )
    }

    private suspend fun jpeg(b: Bitmap): ByteArray = withContext(Dispatchers.Default) {
        val k = minOf(1f, MAX_SIDE / maxOf(b.width, b.height).toFloat())
        val small = if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true) else b
        ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    companion object {
        private const val MAX_COMMAND = 8_000
        private const val MAX_OUTPUT = 60_000
        private const val MAX_SIDE = 1280f
        private const val SETTLE_MS = 600L

        /** Settings pages that decide who may control the phone. */
        private val RIGHTS = setOf("accessibility", "developer", "security", "display-over-apps", "notification-access", "usage-access", "all-files-access")

        const val OFF = "Phone control is off. The user can turn it on, on the phone itself: in Pocketbolt, Settings, Phone control, Turn on. It takes a minute and stays on. Tell them that. " +
            "Meanwhile you can open the right page of Android's settings for them, with `phone settings ...`, where they tap it themselves. Do not pair adb yourself or look for another way in."

        const val NO_SHELL = "There is no adb shell here: that part is optional and needs a computer. Do it on the screen instead, as a person would: phone_touch with do=settings opens the right page " +
            "(for an app: page=app and app=<package>), then tap what needs to be changed. Only what has no button at all, such as removing a built-in app, needs phone_shell: if it comes to that, say so."
    }
}
