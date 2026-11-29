package app.pocketbolt

import app.pocketbolt.bridge.Mcp
import app.pocketbolt.engine.ClaudeParser
import app.pocketbolt.engine.EngineEvent
import app.pocketbolt.engine.a
import app.pocketbolt.engine.b
import app.pocketbolt.engine.o
import app.pocketbolt.engine.s
import app.pocketbolt.guest.Tar
import app.pocketbolt.runs.Cleaner
import app.pocketbolt.runs.Target
import app.pocketbolt.ui.Md
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream

class CleanerTest {
    private fun clean(s: String, chunk: Int = s.length.coerceAtLeast(1)): List<String> {
        val out = mutableListOf<String>()
        val c = Cleaner { out += it }
        s.chunked(chunk).forEach(c::feed)
        c.finish()
        return out
    }

    @Test fun plain() = assertEquals(listOf("a", "", "b"), clean("a\n\nb"))

    @Test fun colors() = assertEquals(listOf("red plain"), clean("\u001b[1;31mred\u001b[0m plain\n"))

    @Test fun ptyLineEndings() = assertEquals(listOf("a", "b"), clean("a\r\nb\r\n"))

    @Test fun progressBarKeepsFinalState() = assertEquals(listOf("100%"), clean("  1%\r 50%\r100%\n"))

    @Test fun shorterRedrawLeavesOldTail() = assertEquals(listOf("ok234"), clean("12" + "234\rok\n"))

    @Test fun eraseToEnd() = assertEquals(listOf("ok"), clean("12345\rok\u001b[K\n"))

    @Test fun oscTitle() = assertEquals(listOf("x"), clean("\u001b]0;title\u0007x\n"))

    @Test fun oscStringTerminator() = assertEquals(listOf("x"), clean("\u001b]8;;http://a\u001b\\x\n"))

    @Test fun backspace() = assertEquals(listOf("abX"), clean("abc\bX\n"))

    @Test fun splitAnywhere() {
        val s = "\u001b[1;31mred\u001b[0m\r\n 1%\r99%\u001b[K\ndone\u001b]0;t\u0007!\n"
        assertEquals(clean(s), clean(s, 1))
        assertEquals(clean(s), clean(s, 3))
    }

    @Test fun endlessLineIsBounded() = assertTrue(clean("x".repeat(20_000)).all { it.length <= 4000 })
}

class MdTest {
    @Test fun runnable() {
        val b = Md.parse("Try:\n\n```bash\nls -la\n```\nthen")
        val code = b.filterIsInstance<Md.Block.Code>().single()
        assertEquals("ls -la", code.code)
        assertTrue(code.closed)
        assertEquals(Target.LINUX, Md.target(code.lang))
    }

    @Test fun unfinishedFenceIsNotClosed() {
        val code = Md.parse("```bash\nrm -rf /tmp/a").single() as Md.Block.Code
        assertFalse("half a command must not be runnable", code.closed)
    }

    @Test fun targets() {
        assertEquals(Target.ANDROID, Md.target("android"))
        assertNull(Md.target("text"))
        assertNull(Md.target(""))
        assertNull(Md.target("python"))
        assertNull(Md.target("console"))
    }

    /** A run is remembered by block index, so indices must not move while more text streams in. */
    @Test fun indicesAreStableWhileStreaming() {
        val full = "a\n```bash\none\n```\nb\n```\nplain\n```\n```sh\ntwo\n```\n"
        val final = Md.parse(full).filterIsInstance<Md.Block.Code>()
        assertEquals(listOf(0, 1, 2), final.map { it.index })
        for (n in 1..full.length) {
            for (c in Md.parse(full.take(n)).filterIsInstance<Md.Block.Code>()) {
                if (c.closed) assertEquals(final[c.index].code, c.code)
            }
        }
    }

    @Test fun fenceInsideListIsDedented() {
        val code = Md.parse("1. do\n   ```bash\n   ls\n     -la\n   ```").filterIsInstance<Md.Block.Code>().single()
        assertEquals("ls\n  -la", code.code)
    }

    @Test fun longerFenceWrapsShorter() {
        val code = Md.parse("````text\n```bash\nls\n```\n````").single() as Md.Block.Code
        assertEquals("```bash\nls\n```", code.code)
        assertNull(Md.target(code.lang))
    }

    @Test fun table() {
        val t = Md.parse("| a | b |\n|---|---|\n| 1 | 2 |").single() as Md.Block.Table
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), t.rows)
    }

    @Test fun heading() = assertEquals(Md.Block.Head(2, "Hi"), Md.parse("## Hi").single())

    @Test fun hashWithoutSpaceIsText() = assertTrue(Md.parse("#1 is first").single() is Md.Block.Para)
}

class ClaudeParserTest {
    private val p = ClaudeParser()
    private fun ev(s: String) = p.parse(s).events

    @Test fun init() = assertEquals(
        EngineEvent.Ready("774827a3", "claude-haiku-5-5"),
        ev("""{"type":"system","subtype":"init","session_id":"774827a3","model":"claude-haiku-5-5"}""").single(),
    )

    @Test fun streamedTextThenFinalShareAKey() {
        ev("""{"type":"stream_event","event":{"type":"message_start","message":{"id":"msg_1"}},"parent_tool_use_id":null}""")
        ev("""{"type":"stream_event","event":{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}},"parent_tool_use_id":null}""")
        val d = ev("""{"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hel"}},"parent_tool_use_id":null}""").single() as EngineEvent.TextDelta
        val f = ev("""{"type":"assistant","message":{"id":"msg_1","content":[{"type":"text","text":"Hello"}]},"parent_tool_use_id":null}""").single() as EngineEvent.TextDone
        assertEquals(d.key, f.key)
        assertEquals("Hello", f.text)
    }

    @Test fun thinkingAndTextDoNotSwap() {
        ev("""{"type":"stream_event","event":{"type":"message_start","message":{"id":"m"}}}""")
        ev("""{"type":"stream_event","event":{"type":"content_block_start","index":0,"content_block":{"type":"thinking"}}}""")
        ev("""{"type":"stream_event","event":{"type":"content_block_start","index":1,"content_block":{"type":"text"}}}""")
        val text = ev("""{"type":"assistant","message":{"id":"m","content":[{"type":"text","text":"T"}]}}""").single() as EngineEvent.TextDone
        assertEquals("m:1", text.key)
        assertFalse(text.thinking)
    }

    /** Recorded from claude 2.1.332. */
    @Test fun permissionRequest() {
        val line = """{"type":"control_request","request_id":"5ac7e9af","request":{"subtype":"can_use_tool","tool_name":"Write","display_name":"Write","input":{"file_path":"/sdcard/hello.txt","content":"hi"},"description":"hello.txt","permission_suggestions":[{"type":"setMode","mode":"acceptEdits","destination":"session"}],"tool_use_id":"toolu_1"}}"""
        val a = ev(line).single() as EngineEvent.Ask
        assertEquals("5ac7e9af", a.id)
        assertEquals("Write /sdcard/hello.txt", a.title)
        assertEquals("hi", a.detail)
        assertTrue(a.canAllowSession)
        assertNotNull(p.pending["5ac7e9af"])
    }

    @Test fun cancelledRequestIsForgotten() {
        ev("""{"type":"control_request","request_id":"x","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"ls"}}}""")
        assertEquals(EngineEvent.AskGone("x"), ev("""{"type":"control_cancel_request","request_id":"x"}""").single())
        assertNull(p.pending["x"])
    }

    @Test fun unknownControlRequestsAreRefusedNotIgnored() {
        val r = p.parse("""{"type":"control_request","request_id":"y","request":{"subtype":"hook_callback"}}""")
        assertEquals("error", r.reply!!.o("response").s("subtype"))
    }

    @Test fun question() {
        val a = ev("""{"type":"control_request","request_id":"q","request":{"subtype":"can_use_tool","tool_name":"AskUserQuestion","input":{"questions":[{"question":"Which?","header":"H","multiSelect":false,"options":[{"label":"A","description":"first"},{"label":"B"}]}]}}}""").single() as EngineEvent.Ask
        assertEquals(listOf("A", "B"), a.questions.single().options.map { it.label })
    }

    @Test fun toolRoundTrip() {
        val s = ev("""{"type":"assistant","message":{"id":"m","content":[{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"ls","description":"List files"}}]}}""").single() as EngineEvent.ToolStart
        assertEquals("List files", s.title)
        assertEquals("ls", s.detail)
        val e = ev("""{"type":"user","message":{"role":"user","content":[{"tool_use_id":"t1","type":"tool_result","content":"a.txt","is_error":false}]}}""").single() as EngineEvent.ToolEnd
        assertEquals(EngineEvent.ToolEnd("t1", "a.txt", false), e)
    }

    @Test fun resultBlocksAsList() {
        val e = ev("""{"type":"user","message":{"content":[{"tool_use_id":"t","type":"tool_result","content":[{"type":"text","text":"x"},{"type":"image"}]}]}}""").single() as EngineEvent.ToolEnd
        assertEquals("x\n[image]", e.output)
    }

    @Test fun subagentsStayInsideTheirCard() =
        assertTrue(ev("""{"type":"assistant","parent_tool_use_id":"t9","message":{"content":[{"type":"text","text":"inner"}]}}""").isEmpty())

    @Test fun signInNeeded() = assertTrue(
        ev("""{"type":"assistant","error":"authentication_failed","message":{"content":[{"type":"text","text":"Please run /login"}]}}""").single() is EngineEvent.NeedsSignIn,
    )

    @Test fun endings() {
        assertNull((ev("""{"type":"result","subtype":"success","is_error":false,"result":"done","duration_ms":7668}""").single() as EngineEvent.TurnEnd).error)
        assertEquals("boom", (ev("""{"type":"result","subtype":"success","is_error":true,"result":"boom"}""").single() as EngineEvent.TurnEnd).error)
        assertEquals("error_max_turns", (ev("""{"type":"result","subtype":"error_max_turns","is_error":true}""").single() as EngineEvent.TurnEnd).error)
    }

    @Test fun rubbishIsIgnored() {
        assertTrue(ev("not json").isEmpty())
        assertTrue(ev("{}").isEmpty())
        assertTrue(ev("[1]").isEmpty())
    }
}

class McpTest {
    private fun handle(s: String) = runBlocking {
        val m = Json.parseToJsonElement(s).jsonObject
        Mcp.handle(m, m["id"] ?: JsonPrimitive(0)) { name, args -> "$name ${args.s("command")}" to false }
    }

    @Test fun lists() = assertEquals(
        listOf("suggest_command", "list_runs", "read_run"),
        handle("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""").o("result").a("tools").map { it.jsonObject.s("name") },
    )

    @Test fun calls() {
        val r = handle("""{"jsonrpc":"2.0","id":"a","method":"tools/call","params":{"name":"suggest_command","arguments":{"command":"ls"}}}""").o("result")
        assertFalse(r.b("isError"))
        assertEquals("suggest_command ls", r.a("content").single().jsonObject.s("text"))
    }

    @Test fun echoesTheClientsProtocol() = assertEquals(
        "2025-11-25",
        handle("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}""").o("result").s("protocolVersion"),
    )

    @Test fun unknownMethod() = assertNotNull(handle("""{"jsonrpc":"2.0","id":1,"method":"nope"}""")["error"])
}

class TarTest {
    private class Links : Tar.Fs {
        val links = HashMap<String, String>()
        val modes = HashMap<String, Int>()
        override fun symlink(target: String, at: File) { links[at.path] = target }
        override fun chmod(f: File, mode: Int) { modes[f.path] = mode }
    }

    /** Runs when -PubuntuTar=<path> is given. */
    @Test fun realUbuntuImage() {
        val tar = System.getProperty("ubuntuTar")?.let(::File)
        assumeTrue(tar != null && tar.exists())
        val dest = Files.createTempDirectory("rootfs").toFile()
        val fs = Links()
        GZIPInputStream(tar!!.inputStream()).use { Tar.extract(it, dest, fs) }
        fun link(p: String) = fs.links.entries.firstOrNull { File(it.key) == File(dest, p) }?.value
        assertEquals("usr/bin", link("bin"))
        assertTrue(File(dest, "usr/bin/bash").length() > 1_000_000)
        assertTrue(File(dest, "usr/bin/apt").isFile)
        assertTrue(File(dest, "etc/os-release").exists() || link("etc/os-release") != null)
        assertTrue("hard links are materialised", File(dest, "usr/bin/perl").length() > 1_000_000)
        assertEquals("setuid bits are dropped", 0x1ed, fs.modes.entries.first { File(it.key) == File(dest, "usr/bin/su") }.value)
        dest.deleteRecursively()
    }
}

class VisibleTest {
    @Test fun ordinaryTextIsLeftAlone() {
        for (t in listOf("ls -la\n\techo \"hi\" | grep x", "caf\u00e9 \u65e5\u672c \u041f\u0440\u0438\u0432\u0435\u0442", "echo \u2705 \u26a0\ufe0f", "mv '\ud83d\udc68\u200d\ud83d\udc67.jpg' x"))
            assertEquals(t, app.pocketbolt.ui.visible(t))
    }

    @Test fun hiddenCharactersAreSpelledOut() {
        assertEquals("rm \u27e8U+202E\u27e9txt", app.pocketbolt.ui.visible("rm \u202etxt"))
        assertEquals("ca\u27e8U+200B\u27e9t", app.pocketbolt.ui.visible("ca\u200bt"))
        assertEquals("a\u27e8U+00A0\u27e9b", app.pocketbolt.ui.visible("a\u00a0b"))
        assertEquals("a\u27e8U+000D\u27e9\nb", app.pocketbolt.ui.visible("a\r\nb"))
        assertEquals("a\u27e8U+001B\u27e9[2K", app.pocketbolt.ui.visible("a\u001b[2K"))
        assertEquals("a\u27e8U+3164\u27e9=1", app.pocketbolt.ui.visible("a\u3164=1"))
        assertEquals("a\u27e8U+E0041\u27e9", app.pocketbolt.ui.visible("a\udb40\udc41"))
    }
}

class ReleaseTest {
    private val sha = "a".repeat(64)
    private fun release(
        tag: String = "v1.2.3", name: String = "pocketbolt-1.2.3.apk", url: String = "https://github.com/skulitom/Pocketbolt/releases/download/v1.2.3/pocketbolt-1.2.3.apk",
        digest: String = "sha256:$sha", size: String = "123", more: String = "",
    ) = app.pocketbolt.update.Release.parse(
        kotlinx.serialization.json.Json.parseToJsonElement(
            """{"tag_name":"$tag","draft":false,${more.ifEmpty { "\"prerelease\":false," }}"assets":[{"name":"other.txt"},{"name":"$name","size":$size,"digest":"$digest","browser_download_url":"$url"}]}""",
        ) as kotlinx.serialization.json.JsonObject,
        "skulitom/Pocketbolt",
    )

    @Test fun aReleaseIsRead() {
        assertEquals("1.2.3", release()?.version)
        assertEquals(sha, release()?.sha256)
        assertEquals(123L, release()?.size)
    }

    @Test fun anythingThatCannotBeVerifiedIsIgnored() {
        assertEquals(null, release(tag = "nightly"))
        assertEquals(null, release(tag = "v1.2.4"))
        assertEquals(null, release(name = "pocketbolt.apk"))
        assertEquals(null, release(url = "https://example.com/pocketbolt-1.2.3.apk"))
        assertEquals(null, release(url = "https://github.com/someone/Pocketbolt/releases/download/v1.2.3/pocketbolt-1.2.3.apk"))
        assertEquals(null, release(digest = ""))
        assertEquals(null, release(digest = "sha256:" + "A".repeat(64)))
        assertEquals(null, release(size = "0"))
        assertEquals(null, release(size = "99999999999"))
    }

    @Test fun draftsAndPrereleasesAreIgnored() {
        assertEquals(null, release(more = "\"prerelease\":true,"))
    }

    @Test fun versions() {
        fun newer(a: String, b: String) = app.pocketbolt.update.Release.newer(a, b)
        assertTrue(newer("0.2.1", "0.2.0"))
        assertTrue(newer("0.10.0", "0.9.9"))
        assertTrue(newer("1.0.0", "0.99.99"))
        assertFalse(newer("0.2.0", "0.2.0"))
        assertFalse(newer("0.2.0", "0.2.1"))
        assertFalse(newer("0.1.9", "0.2.0"))
    }
}

class UxTest {
    private fun tool(t: String, done: Boolean = true) = app.pocketbolt.chat.Item.Tool(t, "Bash", t, done = done)
    private fun think() = app.pocketbolt.chat.Item.Text("k", "hm", thinking = true)
    private fun say() = app.pocketbolt.chat.Item.Text("a", "hello")

    @Test fun stepsBetweenWordsAreOnePart() {
        val p = app.pocketbolt.ui.parts(listOf(app.pocketbolt.chat.Item.User("q"), think(), tool("a"), tool("b"), say(), tool("c")))
        assertEquals(listOf(0 to 0, 1 to 3, 4 to 4, 5 to 5), p.map { it.from to it.to })
        assertEquals(listOf(false, true, false, true), p.map { it.steps })
        assertTrue(app.pocketbolt.ui.parts(emptyList()).isEmpty())
    }

    @Test fun sharedNamesAreHarmless() {
        fun n(s: String, t: String = "") = app.pocketbolt.Inbox.safe(s, t)
        assertEquals("a photo (1).jpg", n("a photo (1).jpg"))
        assertEquals("passwd", n("../../etc/passwd"))
        assertEquals("x.txt", n("C:\\temp\\x.txt"))
        assertEquals("bashrc", n(".bashrc"))
        assertEquals("rf", n("-rf"))
        assertEquals("a_b_c_.png", n("a\nb;c\u202e.png"))
        assertEquals("file.jpg", n("", "image/jpeg"))
        assertEquals("file.pdf", n("...", "application/pdf"))
        assertTrue(n("x".repeat(500) + ".png").let { it.length <= 120 && it.endsWith(".png") })
    }

    @Test fun notificationsReadLikeSpeech() {
        assertEquals("25 GB free\nThe rest is in Download.", app.pocketbolt.Notify.plain("# **25 GB** free\n\n| a | b |\n| - | - |\n\nThe rest is in `Download`.\n---"))
        assertEquals("a link", app.pocketbolt.Notify.plain("a [link](https://example.com)"))
    }

    @Test fun onlyWhatFitsMayBeApprovedUnread() {
        assertTrue(app.pocketbolt.Notify.fits("ls -la"))
        assertFalse(app.pocketbolt.Notify.fits("x".repeat(33)))
        assertFalse("a second line would not be seen", app.pocketbolt.Notify.fits("ls\nrm -rf x"))
        assertFalse(app.pocketbolt.Notify.fits(""))
    }

    @Test fun eras() {
        val now = java.util.GregorianCalendar(2026, 10, 29, 0, 30).timeInMillis
        fun ago(h: Int) = app.pocketbolt.ui.era(now - h * 3600_000L, now)
        assertEquals("Today", ago(0))
        assertEquals("a quarter of an hour before midnight was yesterday", "Yesterday", app.pocketbolt.ui.era(now - 45 * 60_000L, now))
        assertEquals("This week", ago(24 * 3))
        assertEquals("This month", ago(24 * 20))
        assertEquals("Older", ago(24 * 60))
    }

    @Test fun oldChatsStillOpen() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; classDiscriminator = "kind" }
        val f = json.decodeFromString<app.pocketbolt.chat.ChatFile>("""{"meta":{"id":"i","engine":"claude","title":"t"},"items":[{"kind":"user","text":"hi"},{"kind":"note","text":"n","error":true}]}""")
        assertEquals(app.pocketbolt.chat.Item.User("hi"), f.items[0])
        assertFalse((f.items[1] as app.pocketbolt.chat.Item.Note).resume)
        assertFalse(f.meta.running || f.meta.unread)
    }
}

class ContextTest {
    private fun user(t: String) = app.pocketbolt.chat.Item.User(t)
    private fun said(t: String) = app.pocketbolt.chat.Item.Text(t, t)

    @Test fun aPlainMessageIsLeftAlone() = assertEquals("hi", app.pocketbolt.chat.Context.compose("", emptyList(), "hi"))

    /** What happened: the first message never arrived, and "Let's try again" was all the agent got. */
    @Test fun aMessageThatDidNotArriveGoesAlong() {
        val t = app.pocketbolt.chat.Context.compose("", listOf("Find duplicate audiobooks"), "Let's try again")
        assertTrue("Find duplicate audiobooks" in t && t.endsWith("Let's try again") && "may not have reached you" in t)
        assertTrue(t.indexOf("Find duplicate") < t.indexOf("Let's try again"))
    }

    @Test fun aNewConversationIsToldTheOld() {
        val items = listOf(user("one"), said("two"), app.pocketbolt.chat.Item.Text("k", "secret thoughts", thinking = true), user("three"))
        val r = app.pocketbolt.chat.Context.recap(items, 1)
        assertEquals("User: one\n\nYou: two", r)
        val t = app.pocketbolt.chat.Context.compose(r, emptyList(), "three")
        assertTrue("<earlier>" in t && t.endsWith("three"))
    }

    @Test fun aLoneMessageNeedsNoRecap() = assertEquals("", app.pocketbolt.chat.Context.recap(listOf(user("one"), user("two")), 1))

    @Test fun recapsStayShortAndKeepTheEnd() {
        val items = (1..400).flatMap { listOf(user("question $it " + "x".repeat(200)), said("answer $it " + "y".repeat(5000))) }
        val r = app.pocketbolt.chat.Context.recap(items, 0)
        assertTrue(r.length <= app.pocketbolt.chat.Context.RECAP_CHARS + 2000)
        assertTrue("answer 400" in r && "question 1 " !in r && r.startsWith("[earlier messages left out]"))
    }
}
