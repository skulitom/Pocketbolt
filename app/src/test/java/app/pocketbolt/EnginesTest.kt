package app.pocketbolt

import app.pocketbolt.engine.AcpMap
import app.pocketbolt.engine.Answer
import app.pocketbolt.engine.ClaudeParser
import app.pocketbolt.engine.CodexMap
import app.pocketbolt.engine.CodexSpec
import app.pocketbolt.engine.EngineEvent
import app.pocketbolt.engine.Engines
import app.pocketbolt.engine.FULL
import app.pocketbolt.engine.native
import app.pocketbolt.engine.JsonRpc
import app.pocketbolt.engine.SlashCommand
import app.pocketbolt.engine.a
import app.pocketbolt.engine.o
import app.pocketbolt.engine.s
import app.pocketbolt.ui.APP_COMMANDS
import app.pocketbolt.ui.Complete
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

private fun j(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

class HandshakeTest {
    /** Recorded from claude 2.1.332, shortened. */
    @Test fun claudeReportsModelsAndCommands() {
        val ev = ClaudeParser().parse(
            """{"type":"control_response","response":{"subtype":"success","request_id":"i","response":{"commands":[{"name":"compact","description":"Clear history","argumentHint":"<instructions>","builtin":true}],"models":[{"value":"default","resolvedModel":"claude-opus-5-5","displayName":"Default (recommended)","description":"Opus 5.5 · Best for everyday, complex tasks","supportedEffortLevels":["low","max"]},{"value":"fable","displayName":"Fable 5.2","description":"Most capable"}]}}}""",
        ).events
        val m = ev.filterIsInstance<EngineEvent.Models>().single().list
        assertEquals(listOf("", "fable"), m.map { it.id })
        assertEquals("Opus 5.5", m[0].hint)
        assertEquals("Fable 5.2", m[1].label)
        assertEquals(listOf("low", "max"), m[0].efforts)
        assertEquals(SlashCommand("compact", "Clear history", "<instructions>"), ev.filterIsInstance<EngineEvent.Commands>().single().list.single())
    }

    @Test fun otherControlResponsesSayNothing() =
        assertTrue(ClaudeParser().parse("""{"type":"control_response","response":{"subtype":"success","request_id":"x","response":{"mode":"auto"}}}""").events.isEmpty())
}

class DefaultsTest {
    @Test fun everyAgentStartsInAuto() = Engines.all.forEach { assertEquals("auto", it.modes.first().id) }

    /** Full access is offered, because the person asked for it; it is never where an agent starts, and no CLI is told to skip its checks. */
    @Test fun fullAccessIsAChoice() = Engines.all.forEach { e ->
        assertEquals(FULL, e.modes.last().id)
        assertFalse(e.modes.first().id == FULL)
    }

    @Test fun noCliIsToldToSkipItsChecks() = Engines.all.flatMap { it.modes }.map { native(it.id) }.forEach {
        assertFalse(it in listOf(FULL, "bypassPermissions", "never", "dangerously-skip-permissions"))
    }

    @Test fun fullAccessDoesNotHandTheQuestionToAReviewer() = assertEquals("user", CodexSpec.reviewer(FULL))

    @Test fun codexAutoIsReviewed() {
        assertEquals("auto_review", CodexSpec.reviewer("auto"))
        assertEquals("user", CodexSpec.reviewer("ask"))
        assertEquals("an unknown mode must not mean unreviewed", "user", CodexSpec.reviewer("whatever"))
    }
}

class CodexTest {
    private fun n(method: String, p: String) = CodexMap.notification(method, j(p))

    @Test fun textStreamsAndCompletesUnderOneKey() {
        val d = n("item/agentMessage/delta", """{"itemId":"i1","delta":"He"}""").single() as EngineEvent.TextDelta
        val f = n("item/completed", """{"item":{"type":"agentMessage","id":"i1","text":"Hello"}}""").single() as EngineEvent.TextDone
        assertEquals(d.key, f.key)
    }

    @Test fun command() {
        val s = n("item/started", """{"item":{"type":"commandExecution","id":"c","command":"ls\n-la","status":"inProgress"}}""").single() as EngineEvent.ToolStart
        assertEquals("ls", s.title)
        val e = n("item/completed", """{"item":{"type":"commandExecution","id":"c","aggregatedOutput":"x","exitCode":2,"status":"completed"}}""").single() as EngineEvent.ToolEnd
        assertTrue(e.error)
    }

    @Test fun declinedCommandIsAnError() =
        assertTrue((n("item/completed", """{"item":{"type":"commandExecution","id":"c","status":"declined"}}""").single() as EngineEvent.ToolEnd).error)

    @Test fun suggestionsHideBehindTheirRunCard() =
        assertEquals("mcp__pocketbolt__suggest_command", (n("item/started", """{"item":{"type":"mcpToolCall","id":"m","server":"pocketbolt","tool":"suggest_command"}}""").single() as EngineEvent.ToolStart).name)

    @Test fun failedTurn() =
        assertEquals("boom", (n("turn/completed", """{"turn":{"status":"failed","error":{"message":"boom"},"durationMs":1500}}""").single() as EngineEvent.TurnEnd).error)

    @Test fun interruptedTurnIsNotAnError() =
        assertNull((n("turn/completed", """{"turn":{"status":"interrupted","error":null}}""").single() as EngineEvent.TurnEnd).error)

    @Test fun deniedReviewIsShown() =
        assertTrue((n("item/autoApprovalReview/completed", """{"review":{"status":"denied","rationale":"deletes photos"}}""").single() as EngineEvent.Notice).text.contains("deletes photos"))

    @Test fun approvals() {
        val a = CodexMap.ask("7", "item/commandExecution/requestApproval", j("""{"command":"rm x","cwd":"/sdcard"}"""))!!
        assertEquals("rm x", a.detail)
        fun d(x: Answer) = CodexMap.answer("item/commandExecution/requestApproval", x).s("decision")
        assertEquals("accept", d(Answer.Allow))
        assertEquals("acceptForSession", d(Answer.AllowSession))
        assertEquals("decline", d(Answer.Deny("no")))
    }

    @Test fun unknownRequestsAreNotAnswered() = assertNull(CodexMap.ask("1", "item/permissions/requestApproval", j("{}")))

    @Test fun models() {
        val m = CodexMap.models(j("""{"data":[{"id":"a","model":"gpt-a","displayName":"A","hidden":true},{"id":"b","model":"gpt-b","displayName":"B","isDefault":true,"supportedReasoningEfforts":[{"reasoningEffort":"low"}]}]}"""))
        assertEquals(listOf("", "gpt-b"), m.map { it.id })
        assertEquals("B", m[0].hint)
        assertEquals(listOf("low"), m[1].efforts)
    }

    @Test fun skillsBecomeCommands() {
        val paths = HashMap<String, String>()
        val c = CodexMap.commands(j("""{"data":[{"skills":[{"name":"pdf","description":"d","path":"/p/SKILL.md","enabled":true},{"name":"off","path":"/x","enabled":false}]}]}"""), paths)
        assertEquals(listOf("compact", "review", "pdf"), c.map { it.name })
        assertEquals("/p/SKILL.md", paths["pdf"])
    }
}

class AcpTest {
    private val m = AcpMap()
    private fun u(s: String) = m.update(j(s))

    @Test fun chunksShareAKeyUntilAToolIntervenes() {
        val a = u("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"a"}}""").single() as EngineEvent.TextDelta
        val b = u("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"b"}}""").single() as EngineEvent.TextDelta
        assertEquals(a.key, b.key)
        u("""{"sessionUpdate":"tool_call","toolCallId":"t","title":"ls","kind":"execute","status":"pending"}""")
        val c = u("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"c"}}""").single() as EngineEvent.TextDelta
        assertTrue(c.key != b.key)
    }

    @Test fun thoughtsAreSeparate() {
        val a = u("""{"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"hm"}}""").single() as EngineEvent.TextDelta
        val b = u("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"ok"}}""").single() as EngineEvent.TextDelta
        assertTrue(a.thinking && !b.thinking && a.key != b.key)
    }

    @Test fun toolLifecycle() {
        u("""{"sessionUpdate":"tool_call","toolCallId":"t","title":"ls","kind":"execute","status":"pending"}""")
        val e = u("""{"sessionUpdate":"tool_call_update","toolCallId":"t","status":"completed","content":[{"type":"content","content":{"type":"text","text":"out"}}]}""").single()
        assertEquals(EngineEvent.ToolEnd("t", "out", false), e)
    }

    @Test fun permission() {
        val opts = j("""{"o":[{"optionId":"1","kind":"allow_once"},{"optionId":"2","kind":"allow_always"},{"optionId":"3","kind":"reject_once"}]}""").a("o")
        fun pick(a: Answer) = AcpMap.answer(opts, a).o("outcome").s("optionId")
        assertEquals("1", pick(Answer.Allow))
        assertEquals("2", pick(Answer.AllowSession))
        assertEquals("3", pick(Answer.Deny("")))
    }

    @Test fun denyingNeverPicksAnAllowOption() {
        val only = j("""{"o":[{"optionId":"1","kind":"allow_once"}]}""").a("o")
        assertEquals("cancelled", AcpMap.answer(only, Answer.Deny("")).o("outcome").s("outcome"))
    }

    /** Recorded from agy 1.5.20, shortened. */
    @Test fun onlyPocketboltsOwnToolsSkipTheQuestion() {
        assertTrue(AcpMap.isOurs(j("""{"toolCallId":"call_1","name":"mcp_pocketbolt_list_runs","kind":"other","title":"Run mcp_pocketbolt_list_runs"}""")))
        assertFalse("a title is free text", AcpMap.isOurs(j("""{"name":"run_command","title":"mcp_pocketbolt_list_runs"}""")))
        assertFalse(AcpMap.isOurs(j("""{"name":"mcp_pocketbolt_list_runs_and_more"}""")))
        assertFalse(AcpMap.isOurs(j("""{"title":"mcp_pocketbolt_suggest_command"}""")))
    }

    @Test fun modeIds() {
        val ids = listOf("default", "acceptEdits", "https://x/modes/auto")
        assertEquals("https://x/modes/auto", AcpMap.modeId(ids, "auto"))
        assertEquals("acceptEdits", AcpMap.modeId(ids, "accept-edits"))
        assertNull(AcpMap.modeId(ids, "plan"))
    }

    @Test fun commands() = assertEquals(
        listOf(SlashCommand("help", "d", "topic")),
        (u("""{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"/help","description":"d","input":{"hint":"topic"}}]}""").single() as EngineEvent.Commands).list,
    )
}

class JsonRpcTest {
    @Test fun repliesFindTheirCall() {
        val sent = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val rpc = JsonRpc("t", true, { _, m, _ -> requests += m }, { _, _ -> }, { _, _ -> })
        rpc.attach { sent += it }
        var got: Result<JsonObject>? = null
        rpc.call("x", j("{}")) { got = it }
        val id = j(sent.single())["id"].toString()
        rpc.onLine("""{"jsonrpc":"2.0","id":$id,"method":"fs/read","params":{}}""")
        assertNull("a request with the same id is not a reply", got)
        assertEquals(listOf("fs/read"), requests)
        rpc.onLine("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32000,"message":"Authentication required"}}""")
        assertEquals(-32000L, (got!!.exceptionOrNull() as JsonRpc.Err).code)
    }
}

class CompleteTest {
    private val list = listOf("code-review", "compact", "context", "security-review", "review").map { SlashCommand(it) }

    @Test fun ranking() = assertEquals(listOf("review", "code-review", "security-review"), Complete.rank(list, "rev").map { it.name })

    @Test fun onlyWhileTypingTheName() {
        assertEquals("", Complete.slash("/"))
        assertEquals("co", Complete.slash("/co"))
        assertNull(Complete.slash("/compact now"))
        assertNull("a path is not a command", Complete.slash("/sdcard/Download"))
        assertNull(Complete.slash("hi /co"))
    }

    @Test fun atPath() {
        assertEquals("", Complete.at("look at @"))
        assertEquals("Down", Complete.at("look at @Down"))
        assertNull("an e-mail address is not a file", Complete.at("mail me@x"))
        assertNull(Complete.at("@done then more"))
    }

    @Test fun insertingPaths() {
        assertEquals("see @a.txt ", Complete.insertPath("see @a", "a.txt", false))
        assertEquals("see @dir/", Complete.insertPath("see @d", "dir", true))
        assertEquals("see @\"my file.txt\" ", Complete.insertPath("see @my", "my file.txt", false))
    }

    @Test fun filesListFoldersFirstAndHideDotfiles() {
        val d = Files.createTempDirectory("c").toFile()
        d.resolve("b.txt").writeText("")
        d.resolve("album").mkdir()
        d.resolve(".hidden").writeText("")
        assertEquals(listOf("album" to true, "b.txt" to false), Complete.files(d, ""))
        assertEquals(listOf("x/album" to true), Complete.files(d, "x/al"))
        assertEquals(listOf(".hidden" to false), Complete.files(d, ".h"))
        d.deleteRecursively()
    }

    @Test fun appCommandsAreUnique() = assertEquals(APP_COMMANDS.size, APP_COMMANDS.map { it.name }.toSet().size)
}

class TraceTest {
    @Test fun streamsAreCountedNotListed() {
        val t = app.pocketbolt.engine.Trace()
        repeat(500) { t.add(app.pocketbolt.engine.Trace.Kind.IN, """{"update":{"sessionUpdate":"agent_thought_chunk","content":{"text":"w$it"}}}""") }
        t.add(app.pocketbolt.engine.Trace.Kind.IN, """{"update":{"sessionUpdate":"tool_call"}}""")
        assertEquals(listOf("agent_thought_chunk ×500"), t.all().dropLast(1).map { it.text })
        assertEquals(2, t.all().size)
    }

    @Test fun itForgetsTheOldest() {
        val t = app.pocketbolt.engine.Trace()
        repeat(1000) { t.add(app.pocketbolt.engine.Trace.Kind.OUT, "m$it " + "x".repeat(5000)) }
        assertTrue(t.all().size <= 250 && t.all().last().text.startsWith("m999") && t.all().all { it.text.length <= 360 })
    }

    @Test fun oneBadMessageDoesNotEndTheConversation() {
        var got = 0
        val rpc = JsonRpc("t", true, onRequest = { _, _, _ -> }, onNotify = { m, _ -> if (m == "bad") error("boom") else got++ }, onExit = { _, _ -> })
        rpc.onLine("""{"method":"good"}""")
        rpc.onLine("""{"method":"bad"}""")
        rpc.onLine("""{"method":"good"}""")
        assertEquals(2, got)
    }

    @Test fun aRunningToolShowsWhatItPrintedSoFar() {
        val m = AcpMap()
        m.update(j("""{"sessionUpdate":"tool_call","toolCallId":"t","title":"ls","kind":"execute","status":"pending"}"""))
        val o = m.update(j("""{"sessionUpdate":"tool_call_update","toolCallId":"t","status":"in_progress","content":[{"type":"content","content":{"type":"text","text":"a\\nb"}}]}""")).single() as EngineEvent.ToolOutput
        assertEquals("t", o.id)
        assertTrue("a" in o.output && "b" in o.output)
    }
}
