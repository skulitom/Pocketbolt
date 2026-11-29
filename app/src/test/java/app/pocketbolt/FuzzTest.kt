package app.pocketbolt

import app.pocketbolt.engine.AcpMap
import app.pocketbolt.engine.ClaudeParser
import app.pocketbolt.engine.CodexMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** A message of an unexpected shape may mean nothing to us, but it must never throw: that used to end the conversation in silence. */
class FuzzTest {
    private fun j(s: String) = Json.parseToJsonElement(s).jsonObject

    /** [e] with one random value replaced by something of another kind. */
    private fun bend(e: JsonElement, r: Random): JsonElement {
        if (r.nextInt(6) == 0) return odd(r)
        return when (e) {
            is JsonObject -> if (e.isEmpty()) e else e.keys.random(r).let { k -> JsonObject(e + (k to if (r.nextInt(8) == 0) JsonNull else bend(e.getValue(k), r))) }
            is JsonArray -> if (e.isEmpty()) JsonArray(listOf(odd(r))) else r.nextInt(e.size).let { i -> JsonArray(e.toMutableList().also { it[i] = bend(it[i], r) }) }
            else -> odd(r)
        }
    }

    private fun odd(r: Random): JsonElement = when (r.nextInt(8)) {
        0 -> JsonNull
        1 -> JsonPrimitive(r.nextInt())
        2 -> JsonPrimitive("text\n")
        3 -> JsonPrimitive(true)
        4 -> JsonArray(emptyList())
        5 -> JsonArray(listOf(JsonNull, JsonPrimitive(1), JsonArray(emptyList())))
        6 -> JsonObject(emptyMap())
        else -> JsonObject(mapOf("a" to JsonArray(listOf(JsonPrimitive("x")))))
    }

    private fun attack(name: String, seeds: List<String>, rounds: Int = 4000, f: (JsonObject) -> Unit) {
        val bad = LinkedHashMap<String, String>()
        val r = Random(7)
        for (s in seeds) repeat(rounds) {
            var e: JsonElement = j(s)
            repeat(1 + r.nextInt(3)) { e = bend(e, r) }
            val o = e as? JsonObject ?: return@repeat
            try {
                f(o)
            } catch (x: Exception) {
                val at = x.stackTrace.firstOrNull { it.className.startsWith("app.pocketbolt") }
                bad.getOrPut("${x.javaClass.simpleName} at $at") { o.toString().take(300) }
            }
        }
        assertTrue("$name threw:\n" + bad.entries.joinToString("\n") { "${it.key}\n    ${it.value}" }, bad.isEmpty())
    }

    @Test fun acpUpdates() = attack(
        "ACP",
        listOf(
            """{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"a"}}""",
            """{"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"a"}}""",
            """{"sessionUpdate":"tool_call","toolCallId":"t","name":"run_command","title":"ls","kind":"execute","status":"completed","content":[{"type":"content","content":{"type":"text","text":"out"}},{"type":"diff","path":"a","oldText":"b","newText":"c"}],"rawInput":{"CommandLine":"ls"},"rawOutput":{"output":"x"}}""",
            """{"sessionUpdate":"tool_call_update","toolCallId":"t","status":"failed","content":[{"type":"terminal","terminalId":"1"}],"rawOutput":"x"}""",
            """{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"/help","description":"d","input":{"hint":"topic"}}]}""",
            """{"sessionUpdate":"usage_update","used":0,"size":1048576}""",
            """{"sessionUpdate":"plan","entries":[{"content":"x","status":"pending"}]}""",
        ),
    ) { AcpMap().update(it) }

    @Test fun acpRequests() = attack(
        "ACP request",
        listOf("""{"sessionId":"s","toolCall":{"toolCallId":"c","name":"mcp_pocketbolt_list_runs","status":"pending","kind":"other","title":"Run","rawInput":{"toolSummary":"x"}},"options":[{"optionId":"allow","name":"Allow","kind":"allow_once"}]}"""),
    ) {
        val m = AcpMap()
        m.ask("1", it)
        (it["toolCall"] as? JsonObject)?.let(AcpMap::isOurs)
        AcpMap.models(it)
    }

    @Test fun codex() = listOf(
        "item/started" to """{"item":{"type":"commandExecution","id":"c","command":"ls"}}""",
        "item/completed" to """{"item":{"type":"commandExecution","id":"c","status":"completed","exitCode":0,"aggregatedOutput":"x"}}""",
        "item/completed" to """{"item":{"type":"reasoning","id":"c","summary":["a","b"]}}""",
        "item/completed" to """{"item":{"type":"mcpToolCall","id":"c","server":"s","tool":"t","result":{"content":[{"type":"text","text":"x"}]},"error":{"message":"m"}}}""",
        "item/started" to """{"item":{"type":"fileChange","id":"c","changes":[{"path":"p","diff":"d"}]}}""",
        "turn/completed" to """{"turn":{"status":"failed","durationMs":12,"error":{"message":"m"}}}""",
        "item/autoApprovalReview/completed" to """{"review":{"status":"denied","rationale":"r"}}""",
        "error" to """{"willRetry":false,"error":{"message":"m"}}""",
    ).forEach { (m, s) -> attack("Codex $m", listOf(s), 2000) { CodexMap.notification(m, it) } }

    @Test fun claude() = attack(
        "Claude",
        listOf(
            """{"type":"system","subtype":"init","session_id":"s","model":"m"}""",
            """{"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"x"}}}""",
            """{"type":"assistant","message":{"id":"m","content":[{"type":"text","text":"x"},{"type":"tool_use","id":"t","name":"Bash","input":{"command":"ls","description":"d"}},{"type":"thinking","thinking":"t"}]}}""",
            """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t","content":[{"type":"text","text":"x"}],"is_error":false}]}}""",
            """{"type":"result","subtype":"success","is_error":false,"duration_ms":12,"result":"x","errors":["e"]}""",
            """{"type":"control_request","request_id":"r","request":{"subtype":"can_use_tool","tool_name":"Edit","input":{"file_path":"f","old_string":"a","new_string":"b"},"permission_suggestions":[{}]}}""",
            """{"type":"control_request","request_id":"r","request":{"subtype":"can_use_tool","tool_name":"AskUserQuestion","input":{"questions":[{"question":"q","header":"h","options":[{"label":"l","description":"d"}],"multiSelect":false}]}}}""",
            """{"type":"control_response","response":{"subtype":"success","request_id":"i","response":{"commands":[{"name":"c"}],"models":[{"value":"default","description":"d","supportedEffortLevels":["low"]}]}}}""",
            """{"type":"rate_limit_event","rate_limit_info":{"status":"rejected","resetsAt":1795962789,"rateLimitType":"five_hour"}}""",
        ),
        2500,
    ) { ClaudeParser().parse(it.toString()) }
}
