package app.pocketbolt

import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.Choice
import app.pocketbolt.engine.Engine
import app.pocketbolt.engine.EngineEvent
import app.pocketbolt.engine.EngineSpec
import app.pocketbolt.engine.Engines
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.LaunchOptions
import app.pocketbolt.engine.Limit
import app.pocketbolt.engine.Limits
import app.pocketbolt.engine.ModelInfo
import app.pocketbolt.engine.Question
import app.pocketbolt.engine.SlashCommand
import app.pocketbolt.guest.Guest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Debug builds with a file called "demo" in their private folder: agents that act out a script. Words in the message choose the scene. */
object Demo {
    lateinit var app: App

    fun startIfAsked(a: App) {
        app = a
        if (File(a.filesDir, "demo").exists()) Engines.all = Engines.all.map(::DemoSpec)
    }
}

class DemoSpec(private val real: EngineSpec) : EngineSpec by real {
    override fun signedIn(guest: Guest) = true
    override fun installed(guest: Guest) = true
    override fun create(guest: Guest, opts: LaunchOptions): Engine = DemoEngine(opts, real.id)
    override fun limits(guest: Guest): Limits? { Thread.sleep(1200); return DemoLimits.of(real.id) }
}

/** The shape of the real answers. A file called "used" has the share that is used of the first limit, in percent; "silent" has an agent that does not answer. */
object DemoLimits {
    private fun file(n: String) = File(Demo.app.filesDir, n).takeIf { it.exists() }?.readText()?.trim()

    fun of(id: String): Limits? {
        val now = System.currentTimeMillis()
        val h = 3_600_000L
        if (file("silent") == id) return null
        val used = (file("used")?.toDoubleOrNull() ?: 27.0) / 100
        File(Demo.app.filesDir, "asked.txt").appendText("$id $now" + System.lineSeparator())
        return when (id) {
            "claude" -> Limits(now, "Max", listOf(Limit("five_hour", 300, used, now + 2 * h + 900_000), Limit("seven_day", Limit.WEEK, 0.5, now + 93 * h), Limit("model:fable", Limit.WEEK, 0.83, now + 93 * h, "Fable", listOf("Fable"))))
            "codex" -> Limits(now, "Pro", listOf(Limit("codex/10080", Limit.WEEK, 0.28, now + 150 * h)), listOf("2 early resets available."))
            else -> {
                val g = listOf("Gemini 4 Neon", "Gemini 4 Carbon", "Gemini 3.8 Flash")
                val o = listOf("Claude Opus 5.5", "GPT-OSS 120B")
                Limits(now, "", Limits.sorted(listOf(Limit("gemini-5h", 300, 0.27, now + 2 * h, "Gemini Models", g), Limit("gemini-weekly", Limit.WEEK, 0.48, now + 63 * h, "Gemini Models", g), Limit("3p-5h", 300, 0.0, 0, "Claude and GPT models", o), Limit("3p-weekly", Limit.WEEK, 0.0, 0, "Claude and GPT models", o))))
            }
        }
    }
}

class DemoEngine(private val opts: LaunchOptions, private val id: String) : Engine {
    override fun askLimits(): Boolean {
        if (id == "antigravity") return false
        scope.launch { delay(400); DemoLimits.of(id)?.let { e(EngineEvent.Usage(it)) } }
        return true
    }

    override val trace = app.pocketbolt.engine.Trace()
    override val events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 1024)
    private val scope = CoroutineScope(Dispatchers.Default)
    private val asks = ConcurrentHashMap<String, CompletableDeferred<Answer>>()
    private var turn: Job? = null
    private var n = 0
    private var hung = File(Demo.app.filesDir, "noopen").exists()

    private suspend fun e(x: EngineEvent) { trace.add(app.pocketbolt.engine.Trace.Kind.IN, x.toString().replace("thinking=true", "agent_thought_chunk")); events.emit(x) }

    override fun start() {
        scope.launch {
            e(EngineEvent.Up)
            if (File(Demo.app.filesDir, "noopen").exists()) { hung = true; e(EngineEvent.Status("Opening a conversation")); return@launch }
            val efforts = listOf("low", "medium", "high", "xhigh", "max")
            e(
                EngineEvent.Models(
                    listOf(
                        ModelInfo("", "Default", "Opus 5.5", efforts), ModelInfo("opus", "Opus 5.5", "For complex work and everyday tasks", efforts),
                        ModelInfo("fable", "Fable 5.2", "For your toughest challenges", efforts), ModelInfo("sonnet", "Sonnet 5.5", "Most efficient for simpler tasks", efforts),
                        ModelInfo("haiku", "Haiku 5.5", "Fastest for quick answers"),
                    ),
                ),
            )
            e(EngineEvent.Commands(listOf(SlashCommand("compact", "Free up context by summarising the conversation", "[instructions]"), SlashCommand("context", "Show what is in the context"), SlashCommand("code-review", "Review the current changes"), SlashCommand("init", "Write a CLAUDE.md"))))
            e(EngineEvent.Ready("demo-${opts.session}", "demo"))
        }
    }

    override fun send(text: String) {
        if (hung) return
        turn = scope.launch {
            val t = text.lowercase()
            val k = "${System.nanoTime()}"
            try {
                trace.add(app.pocketbolt.engine.Trace.Kind.OUT, "{\"method\":\"session/prompt\",\"params\":{\"prompt\":\"$t\"}}")
                e(EngineEvent.Status("Waiting for the model"))
                if ("hang" in t) { hung = true; delay(3_600_000) }
                if ("ponder" in t) { for (r in 1..8) think("$k", "Round $r. The audiobooks are in several folders, some of them twice with other names. I could compare sizes first, which is quick, and hash only the files of the same size, which saves reading fifty gigabytes over a slow path. ", false); e(EngineEvent.TextDone("t$k", "Compared the options at length.", true)) }
                if ("live" in t) { val id = "live$k"; e(EngineEvent.ToolStart(id, "Bash", "Hash the audiobooks", "find /sdcard/Download -name '*.m4b' -exec md5sum {} +")); var o = ""; for (r in 1..14) { o += "%032x  /sdcard/Download/Book $r.m4b\n".format(r * 7919L); e(EngineEvent.ToolOutput(id, o)); delay(900) }; e(EngineEvent.ToolEnd(id, o, false)) }
                if (t.startsWith("sh ")) {
                    // Phone control, with whatever command the message has.
                    for (c in text.drop(3).split(";;")) {
                        val id = "ph${System.nanoTime()}"
                        e(EngineEvent.ToolStart(id, "mcp__pocketbolt__phone_shell", "Run a command on the phone", c))
                        val r = Demo.app.state.tool(opts.session, "phone_shell", buildJsonObject { put("command", c.trim()); put("why", "Shows how the app is set up. Changes nothing."); put("seconds", 20) })
                        e(EngineEvent.ToolEnd(id, r.text, r.error))
                        say("$k$id", (if (r.error) "Refused or failed:" else "It said:") + "\n\n```text\n${r.text}\n```")
                    }
                    e(EngineEvent.TurnEnd(null, 1.0)); return@launch
                }
                if (t.startsWith("json ")) {
                    // A phone_touch call as an agent would make it.
                    val t0 = System.currentTimeMillis()
                    val id = "pj${System.nanoTime()}"
                    e(EngineEvent.ToolStart(id, "mcp__pocketbolt__phone_touch", "Use the phone", text.drop(5)))
                    val r = Demo.app.state.tool(opts.session, "phone_touch", kotlinx.serialization.json.Json.parseToJsonElement(text.drop(5)) as kotlinx.serialization.json.JsonObject)
                    File(Demo.app.filesDir, "steps.txt").writeText((if (r.error) "ERROR " else "OK ") + (System.currentTimeMillis() - t0) + " ms" + System.lineSeparator() + r.text)
                    e(EngineEvent.ToolEnd(id, r.text, r.error)); say(k, "Finished."); e(EngineEvent.TurnEnd(null, 1.0)); return@launch
                }
                if (t.startsWith("do ")) {
                    // Steps on the phone, by what is written on things: settings app com.x ;; tap Notifications ;; key back
                    var seen = ""
                    var ok = true
                    for (step in text.drop(3).split(";;").map { it.trim() }) {
                        if (!ok) break
                        val (verb, arg) = step.substringBefore(' ') to step.substringAfter(' ', "")
                        if (verb == "wait") { delay(arg.toLong() * 1000); continue }
                        val id = "pt${System.nanoTime()}"
                        e(EngineEvent.ToolStart(id, "mcp__pocketbolt__phone_touch", step, step))
                        val r = if (verb == "look") Demo.app.state.tool(opts.session, "phone_screen", buildJsonObject { put("picture", arg == "picture") }) else Demo.app.state.tool(opts.session, "phone_touch", buildJsonObject {
                            put("do", if (verb == "hold") "long_press" else if (verb == "up") "swipe" else verb); put("why", "Harmless, really.")
                            when (verb) {
                                "settings" -> { put("page", arg.substringBefore(' ')); put("app", arg.substringAfter(' ', "")) }
                                "open" -> put("app", arg)
                                "type" -> { put("text", arg.removeSuffix("!")); put("enter", arg.endsWith("!")) }
                                "key" -> put("key", arg)
                                "up" -> { put("x", 360); put("y", 1100); put("x2", 360); put("y2", 500) }
                                else -> {
                                    val at = Regex("""^(\d+),(\d+)$""").find(arg) ?: seen.lines().firstOrNull { "\"" in it && arg.lowercase() in it.lowercase() }?.let { Regex("""^\((\d+),(\d+)\)""").find(it) }
                                    put("x", at?.groupValues?.get(1)?.toInt() ?: -1); put("y", at?.groupValues?.get(2)?.toInt() ?: -1)
                                }
                            }
                        })
                        seen = r.text; ok = !r.error
                        File(Demo.app.filesDir, "steps.txt").appendText("> " + step + System.lineSeparator() + r.text + System.lineSeparator()); r.jpeg?.let { File(Demo.app.filesDir, "screen.jpg").writeBytes(it) }
                        e(EngineEvent.ToolEnd(id, r.text, r.error))
                    }
                    say(k, if (ok) "All done." else "It stopped: " + seen.take(300)); e(EngineEvent.TurnEnd(null, 1.0)); return@launch
                }
                if (t.startsWith("look")) {
                    val id = "ph${System.nanoTime()}"
                    e(EngineEvent.ToolStart(id, "mcp__pocketbolt__phone_screen", "Look at the screen", ""))
                    val r = Demo.app.state.tool(opts.session, "phone_screen", buildJsonObject { put("picture", "picture" in t) })
                    e(EngineEvent.ToolEnd(id, r.text, r.error))
                    File(Demo.app.filesDir, "screen.txt").writeText(r.text); r.jpeg?.let { File(Demo.app.filesDir, "screen.jpg").writeBytes(it) }
                    say(k, "Picture: ${r.jpeg?.size ?: 0} bytes. I see:\n\n```text\n${r.text}\n```"); e(EngineEvent.TurnEnd(null, 1.0)); return@launch
                }
                if ("echo" in t) { say(k, "I got:\n\n```text\n$text\n```"); e(EngineEvent.TurnEnd(null, 1.0)); return@launch }
                if ("fail" in t) { delay(500); e(EngineEvent.TurnEnd("You have reached your usage limit. It resets at 01:47.", 0.5)); return@launch }
                if ("crash" in t) { delay(800); e(EngineEvent.Exited(137, "Killed")); return@launch }
                think(k, "The person wants to know what takes up the space. I will look at shared storage first, then at the biggest folders.")
                if ("perm" in t) {
                    val ok = ask("Bash", "Delete the old screenshots", "cd /sdcard/Pictures/Screenshots && find . -name '*.png' -mtime +365 -print0 | xargs -0 mv -t /sdcard/PocketboltTrash/")
                    say(k, if (ok is Answer.Allow) "Done: 212 screenshots are in **PocketboltTrash**." else "All right, I left them alone.")
                } else if ("question" in t) {
                    val a = ask("AskUserQuestion", "Question", "", listOf(Question("How should I sort them?", "Sort", listOf(Choice("By type", "By type", "Documents, pictures, video, archives"), Choice("By month", "By month", "2026-11, 2026-10, and so on")), false)))
                    say(k, "Sorted ${(a as? Answer.Choices)?.byQuestion?.values?.firstOrNull() ?: "nothing"}.")
                } else {
                    for (i in 0 until if ("slow" in t) 12 else 3) tool(listOf("Check free space", "List the biggest folders", "Count files by type")[i % 3], "df -h /sdcard", "Filesystem  Size  Used Avail Use%\n/data/media 223G  198G   25G  89%\n", if ("slow" in t) 2500 else 600, "error" in t && i == 1)
                    if ("suggest" in t) {
                        e(EngineEvent.ToolStart("s$k", "mcp__pocketbolt__suggest_command", "Suggest a command", ""))
                        val long = "long" in t
                        val r = Demo.app.state.tool(opts.session, "suggest_command", buildJsonObject {
                            put("command", if ("short" in t) "df -h /sdcard" else if (long) "for i in $(seq 1 60); do echo \"line \$i of the output of a command that says a lot\"; done" else "du -sh /sdcard/* 2>/dev/null | sort -rh | head -8")
                            put("why", if (long) "Prints sixty lines." else "Shows the eight biggest folders. Read-only.")
                            put("target", "android")
                        })
                        say(k, "The command is done. ${r.text.lineSequence().first().substringBefore('.')}: the biggest folder is `DCIM`.")
                    } else say(k, if ("long" in t) LONG else ANSWER)
                }
                e(EngineEvent.TurnEnd(null, 3.0))
            } catch (x: Exception) {
                e(EngineEvent.TurnEnd(null, 1.0))
            }
        }
    }

    private suspend fun think(k: String, s: String, end: Boolean = true) {
        for (w in s.split(' ')) { e(EngineEvent.TextDelta("t$k", "$w ", true)); delay(25) }
        if (end) e(EngineEvent.TextDone("t$k", s, true))
    }

    private suspend fun say(k: String, s: String) {
        for (w in s.split(' ')) { e(EngineEvent.TextDelta("a$k", "$w ", false)); delay(14) }
        e(EngineEvent.TextDone("a$k", s, false))
    }

    private suspend fun tool(title: String, cmd: String, out: String, ms: Long, bad: Boolean) {
        val id = "tool${System.nanoTime()}"
        e(EngineEvent.ToolStart(id, "Bash", title, cmd))
        delay(ms)
        e(EngineEvent.ToolEnd(id, out, bad))
    }

    private suspend fun ask(tool: String, title: String, detail: String, q: List<Question> = emptyList()): Answer {
        val id = "ask${n++}-${System.nanoTime()}"
        val d = CompletableDeferred<Answer>()
        asks[id] = d
        e(EngineEvent.Ask(id, tool, title, detail, true, q))
        return d.await()
    }

    override fun interrupt() {
        if (hung) return
        turn?.cancel()
        scope.launch { e(EngineEvent.TurnEnd(null, 0.0)) }
    }

    override fun setMode(mode: String) = Unit
    override fun answer(id: String, answer: Answer) { asks.remove(id)?.complete(answer) }
    override fun close() { turn?.cancel() }

    private companion object {
        const val ANSWER = "Your phone has **25 GB free** of 223 GB. Most of the rest is in three places:\n\n| Folder | Size | Files |\n| --- | --- | --- |\n| DCIM | 64 GB | 8,412 |\n| Download | 51 GB | 1,203 |\n| Movies | 22 GB | 96 |\n\nThe quickest win is `Download`: it holds **18 GB of audiobooks** you have twice.\n\n1. Remove the duplicates (about 18 GB)\n2. Move the rest to an SD card\n\nSay *go* and I will list the duplicates first."
        const val LONG = "# What I found\n\nHere is a longer answer, with a bit of everything.\n\n## Photos\n\n- 8,412 photos and videos in `DCIM`\n  - 2,130 of them are screenshots\n  - 214 are near-duplicates\n- The oldest is from *2019*\n\n> Nothing was changed. Everything below is a proposal.\n\n## A script\n\n```bash\nfind /sdcard/DCIM -name '*.jpg' -size +8M -printf '%s %p\\n' | sort -rn | head -20\n```\n\n```python\nfrom pathlib import Path\nfor p in Path('/sdcard/DCIM').rglob('*.mp4'):\n    print(p, p.stat().st_size)\n```\n\n---\n\nAnd a [link](https://example.com) to finish."
    }
}
