package app.pocketbolt.control

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.os.SystemClock
import app.pocketbolt.AppState
import app.pocketbolt.bridge.Mcp
import app.pocketbolt.bridge.Phone
import app.pocketbolt.bridge.Reply
import app.pocketbolt.chat.Chat
import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.Engines
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.a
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
        if (h == null && !Control.on) return@withContext Reply(off(), error = true)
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

    /** One thing to do, once it is known what it is about. [detail] is Pocketbolt's description of it; [still], that it is still what would happen. */
    private class Step(val detail: String, val grave: Boolean, val still: () -> Boolean, val go: suspend () -> String?)

    /** Why a step cannot be done, for the agent. */
    private class No(message: String) : Exception(message)

    suspend fun touch(session: String, args: JsonObject): Reply = withContext(Dispatchers.Main) {
        val h = Control.hands ?: return@withContext Reply(if (Control.on) "phone_touch needs Phone control to be turned on in Pocketbolt's settings. Until then use phone_shell: input tap, input swipe, input text, input keyevent." else off(), error = true)
        shut(h)?.let { return@withContext it }
        val why = args.s("why").orEmpty().take(300)
        try {
            if ("steps" in args) steps(session, h, why, args.a("steps").mapNotNull { it as? JsonObject })
            else {
                val s = step(h, args, 0)
                val asked = allowed(session, why, s.detail, s.grave)
                asked.no?.let { return@withContext it }
                if (asked.asked) again(s)
                shut(h)?.let { return@withContext it }
                use(session) {
                    show(session, h)
                    s.go()?.let { throw No(it) }
                    delay(SETTLE_MS)
                    show(session, h)
                    Reply(text("Done. On the screen now:", h))
                }
            }
        } catch (e: No) {
            Reply(e.message.orEmpty(), error = true)
        }
    }

    /** The person took their time to answer, perhaps in Pocketbolt. What they were asked about has to be there still. */
    private suspend fun again(s: Step) {
        if (state.phone.onScreen) leave()
        repeat(10) { if (!s.still()) delay(200) }
        if (!s.still()) throw No("The screen changed while the user was asked. Look at it again.")
    }

    /** A whole list of steps, seen and allowed at once, with nothing in between but waiting for the screen. */
    private suspend fun steps(session: String, h: Hands, why: String, list: List<JsonObject>): Reply {
        if (list.isEmpty() || list.size > MAX_STEPS) throw No("steps is a list of 1 to $MAX_STEPS.")
        val said = list.mapIndexed { i, a -> "${i + 1}. " + (plan(a) ?: throw No("Step ${i + 1}: in a list, say by name what is to be touched (on, onto), so that the user can see what they allow.")) }
        val asked = allowed(session, why, said.joinToString("\n"))
        asked.no?.let { return it }
        if (asked.asked && state.phone.onScreen) leave()
        return use(session) {
            for ((i, a) in list.withIndex()) {
                shut(h)?.let { return@use it }
                try {
                    val s = step(h, a, WAIT_MS)
                    if (s.grave) {
                        val one = allowed(session, why, s.detail, true)
                        one.no?.let { throw No(it.text) }
                        again(s)
                    }
                    if (session !in running) throw No("The user stopped you.")
                    show(session, h)
                    s.go()?.let { throw No(it) }
                } catch (e: No) {
                    return@use Reply(text("Step ${said[i]}\ndid not work: ${e.message} The ${i} before it did. On the screen now:", h), error = true)
                }
                settle(h)
            }
            Reply(text("All ${list.size} steps are done. On the screen now:", h))
        }
    }

    /** Until nothing moves any more, or it has gone on for too long. */
    private suspend fun settle(h: Hands) {
        var before = ""
        for (i in 0 until 10) {
            delay(140)
            val now = ScreenText.format(h.windows().map { it.top })
            if (now.isNotEmpty() && now == before) return
            before = now
        }
    }

    /** A step in words, from what was asked for alone. Null if that does not say what it would touch. */
    private fun plan(a: JsonObject): String? {
        val on = a.s("on")?.ifBlank { null }?.take(120)
        val onto = a.s("onto")?.ifBlank { null }?.take(120)
        return when (a.s("do")) {
            "tap" -> on?.let { "Tap “$it”" }
            "long_press" -> on?.let { "Press and hold “$it”" }
            "action" -> on?.let { "“${a.s("action").orEmpty()}” on “$it”" }
            "drag" -> if (on == null) null else if (onto != null) "Drag “$on” onto “$onto”" else if ("x2" in a) "Move “$on” to another place" else null
            "type" -> "Type “${a.s("text").orEmpty().take(200)}”" + (on?.let { " into “$it”" } ?: "") + if (a.b("enter")) ", and press Enter" else ""
            "swipe" -> "Swipe " + (a.s("dir") ?: "")
            "key" -> "Press ${a.s("key").orEmpty().replace('_', ' ')}"
            "open" -> "Open ${a.s("app").orEmpty().take(80)}"
            "settings" -> "Open the settings: ${a.s("page").orEmpty().replace('-', ' ')} ${a.s("app").orEmpty().take(80)}".trim()
            "wait" -> "Wait" + (a.s("for")?.let { " for “${it.take(80)}”" } ?: "")
            else -> throw No("do is one of: $DO.")
        }?.trim()
    }

    /** The thing called [name], in a window that is not Pocketbolt's. */
    private class Hit(val pkg: String, val node: Node, val label: String, val window: String)

    private suspend fun hit(h: Hands, name: String, waitMs: Long, editable: Boolean = false): Hit {
        val until = SystemClock.elapsedRealtime() + waitMs
        while (true) {
            val found = h.windows().flatMap { w -> ScreenText.find(listOf(w.top), name, editable).map { Hit(w.pkg, it.first, it.second, ScreenText.all(listOf(w.top)).take(6000)) } }
            if (found.size == 1) return found[0]
            if (found.size > 1) throw No("“$name” could be any of: " + found.take(8).joinToString("; ") { f -> "“${f.label.take(60)}” at (${f.node.box[0]},${f.node.box[1]})" } + ". Say more of it, or touch it by its place.")
            if (SystemClock.elapsedRealtime() >= until) throw No("There is nothing called “$name” on the screen" + (if (editable) " to type into." else "."))
            delay(200)
        }
    }

    private fun there(h: Hands, was: Hit, name: String, editable: Boolean = false) =
        h.windows().any { w -> w.pkg == was.pkg && ScreenText.find(listOf(w.top), name, editable).any { it.second == was.label } }

    /** Enter sends a message, or an order, except where there is nobody to send one to. */
    private fun sends(pkg: String, enter: Boolean): Boolean {
        if (!enter || pkg == "com.android.settings") return false
        val home = state.app.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        return pkg != home?.activityInfo?.packageName
    }

    private suspend fun step(h: Hands, a: JsonObject, waitMs: Long): Step {
        val x = Mcp.intArg(a, "x", -1)
        val y = Mcp.intArg(a, "y", -1)
        val on = a.s("on")?.ifBlank { null }
        val missed = "Android did not let the touch through. Look at the screen again."
        when (val what = a.s("do").orEmpty()) {
            "tap", "long_press" -> {
                val verb = if (what == "tap") "Tap" else "Press and hold"
                if (on != null) {
                    val t = hit(h, on, waitMs)
                    return Step("$verb “${t.label.take(200)}” in ${label(t.pkg)}", GraveTouch.test(t.pkg, t.label, t.window), { there(h, t, on) }) {
                        val n = hit(h, on, 500).node
                        if (if (what == "tap") h.click(n) else h.longClick(n)) null else missed
                    }
                }
                val spot = h.spot(x, y) ?: throw No("There is nothing to touch at ($x,$y). Look at the screen again.")
                if (spot.pkg == state.app.packageName) throw No(Hands.OWN)
                if (spot.password && what == "long_press") throw No("That is a password field. The user types there, not you.")
                return Step("$verb “${spot.label.ifEmpty { "a place without a name" }.take(200)}” in ${label(spot.pkg)}", GraveTouch.test(spot.pkg, spot.label, spot.window), { h.spot(x, y) == spot }) {
                    if (h.stroke(x, y, ms = if (what == "tap") 60 else 800)) null else missed
                }
            }
            "action" -> {
                val name = a.s("action").orEmpty()
                val t = hit(h, on ?: throw No("action needs on, and action: one of the names in braces after a thing."), waitMs)
                return Step("“$name” on “${t.label.take(200)}” in ${label(t.pkg)}", GraveTouch.test(t.pkg, "$name ${t.label}", t.window), { there(h, t, on) }) {
                    if (h.action(hit(h, on, 500).node, name)) null else "“$name” is not among what can be done with it: ${t.node["actions"].ifEmpty { "nothing is offered" }}."
                }
            }
            "drag" -> {
                val from = on?.let { hit(h, it, waitMs) }
                val onto = a.s("onto")?.ifBlank { null }
                val to = onto?.let { hit(h, it, waitMs) }
                fun mid(n: Node) = (n.box[0] + n.box[2]) / 2 to (n.box[1] + n.box[3]) / 2
                val (x1, y1) = from?.let { mid(it.node) } ?: (x to y)
                val (x2, y2) = to?.let { mid(it.node) } ?: (Mcp.intArg(a, "x2", -1) to Mcp.intArg(a, "y2", -1))
                val one = h.spot(x1, y1)
                val two = h.spot(x2, y2)
                if (one == null || two == null) throw No("drag needs on or x and y, and onto or x2 and y2, on the screen.")
                if (one.pkg == state.app.packageName || two.pkg == state.app.packageName) throw No(Hands.OWN)
                val where = to?.let { " onto “${it.label.take(120)}”" } ?: two.label.takeIf { it.isNotEmpty() }?.let { " to “${it.take(120)}”" } ?: " to another place"
                return Step("Drag “${(from?.label ?: one.label).ifEmpty { "something without a name" }.take(120)}”$where in ${label(one.pkg)}", GraveTouch.test(two.pkg, two.label, ""), { h.spot(x1, y1) == one && h.spot(x2, y2) == two }) {
                    if (h.drag(x1, y1, x2, y2)) null else missed
                }
            }
            "swipe" -> {
                val size = h.resources.displayMetrics
                val (cx, cy) = size.widthPixels / 2 to size.heightPixels / 2
                val (dx, dy) = when (a.s("dir")) { "up" -> 0 to -size.heightPixels / 4; "down" -> 0 to size.heightPixels / 4; "left" -> -size.widthPixels * 2 / 5 to 0; "right" -> size.widthPixels * 2 / 5 to 0; else -> 0 to 0 }
                val toward = dx != 0 || dy != 0
                val (x1, y1) = if (toward) cx - dx to cy - dy else x to y
                val (x2, y2) = if (toward) cx + dx to cy + dy else Mcp.intArg(a, "x2", x) to Mcp.intArg(a, "y2", y)
                val spot = h.spot(x1, y1)
                if (spot == null || x2 < 0 || y2 < 0) throw No("swipe needs dir (up, down, left, right), or x, y, x2 and y2 on the screen.")
                if (spot.pkg == state.app.packageName) throw No(Hands.OWN)
                return Step("Swipe ${a.s("dir").orEmpty()} in ${label(spot.pkg)}".replace("  ", " "), false, { h.spot(x1, y1)?.pkg == spot.pkg }) {
                    if (h.stroke(x1, y1, x2, y2, 350)) null else "Android did not let the swipe through."
                }
            }
            "type" -> {
                val text = a.s("text").orEmpty()
                val enter = a.b("enter")
                val end = if (enter) ", and press Enter" else ""
                if (on != null) {
                    val t = hit(h, on, waitMs, editable = true)
                    return Step("Type “${text.take(400)}” into “${t.label.ifEmpty { on }.take(100)}” in ${label(t.pkg)}$end", sends(t.pkg, enter) || GraveTouch.test(t.pkg, "", ""), { there(h, t, on, editable = true) }) {
                        h.typeInto(hit(h, on, 500, editable = true).node, text, enter)
                    }
                }
                val until = SystemClock.elapsedRealtime() + waitMs
                while (h.field() == null && SystemClock.elapsedRealtime() < until) delay(200)
                val field = h.field() ?: throw No("No text field has the focus. Tap one first, or say which (on).")
                return Step("Type “${text.take(400)}” into ${field.second} in ${label(field.first)}$end", sends(field.first, enter) || GraveTouch.test(field.first, "", ""), { h.field() == field }) { h.type(text, enter) }
            }
            "key" -> {
                val key = a.s("key").orEmpty()
                if (key !in Hands.KEYS) throw No("key is one of: ${Hands.KEYS.keys.joinToString(", ")}")
                return Step("Press ${key.replace('_', ' ')}", false, { true }) { if (h.key(key)) null else "Android did not take that key." }
            }
            "open" -> {
                val app = a.s("app").orEmpty()
                val pm = state.app.packageManager
                val found = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                val pkg = found.firstOrNull { it.activityInfo.packageName == app }?.activityInfo?.packageName
                    ?: found.filter { it.loadLabel(pm).toString().equals(app, ignoreCase = true) }.singleOrNull()?.activityInfo?.packageName
                    ?: throw No("No app that can be opened is called “$app”. `phone apps` lists them.")
                return Step("Open ${label(pkg)}", false, { true }) { go(h, pm.getLaunchIntentForPackage(pkg)) }
            }
            "settings" -> {
                val page = a.s("page").orEmpty().ifEmpty { "main" }
                val pkg = a.s("app").orEmpty()
                val i = Phone.page(page, pkg) ?: throw No("page is one of: ${Phone.PAGES.keys.joinToString(", ")}. ${Phone.PER_APP.joinToString(" and ")} need app, a package name.")
                return Step("Open the settings: ${page.replace('-', ' ')}" + if (pkg.isEmpty()) "" else " of ${label(pkg)}", page in RIGHTS, { true }) { go(h, i) }
            }
            "wait" -> {
                val wanted = a.s("for")?.ifBlank { null }
                return Step("Wait" + (wanted?.let { " for “$it”" } ?: ""), false, { true }) {
                    if (wanted == null) delay(Mcp.intArg(a, "ms", 1000).coerceIn(0, 10_000).toLong())
                    else {
                        val until = SystemClock.elapsedRealtime() + 10_000
                        while (h.windows().none { ScreenText.find(listOf(it.top), wanted).isNotEmpty() }) {
                            if (SystemClock.elapsedRealtime() > until) throw No("“$wanted” did not appear within 10 seconds.")
                            delay(250)
                        }
                    }
                    null
                }
            }
            else -> throw No("do is one of: $DO. Not: $what")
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
        if (!Control.on) return Reply(if (Control.hands != null) NO_SHELL else off(), error = true)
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
            Reply(off(), error = true)
        } finally {
            running -= session
        }
    }

    private fun off(): String = state.watch.lost?.let { "${it.title}. ${it.text} Pocketbolt shows the user a button for it. " }.orEmpty() + OFF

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
        private const val MAX_STEPS = 60

        /** How long a step of a list waits for what it is about to appear. */
        private const val WAIT_MS = 4_000L
        private const val DO = "tap, long_press, drag, action, swipe, type, key, open, settings, wait"

        /** Settings pages that decide who may control the phone. */
        private val RIGHTS = setOf("accessibility", "developer", "security", "display-over-apps", "notification-access", "usage-access", "all-files-access")

        const val OFF = "Phone control is off. The user can turn it on, on the phone itself: in Pocketbolt, Settings, Phone control, Turn on. It takes a minute and stays on. Tell them that. " +
            "Meanwhile you can open the right page of Android's settings for them, with `phone settings ...`, where they tap it themselves. Do not pair adb yourself or look for another way in."

        const val NO_SHELL = "There is no adb shell here: that part is optional and needs a computer. Do it on the screen instead, as a person would: phone_touch with do=settings opens the right page " +
            "(for an app: page=app and app=<package>), then tap what needs to be changed. Only what has no button at all, such as removing a built-in app, needs phone_shell: if it comes to that, say so."
    }
}
