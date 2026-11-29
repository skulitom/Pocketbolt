package app.pocketbolt.engine

import app.pocketbolt.guest.Proc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * JSON-RPC 2.0 over a child's stdio, one message per line, requests in both
 * directions. Codex's app-server and ACP agents both speak it. Callbacks run on
 * the reader thread, in order.
 */
class JsonRpc(
    private val name: String,
    /** Codex leaves the "jsonrpc" member out; ACP requires it. */
    private val versioned: Boolean,
    private val onRequest: (id: JsonElement, method: String, params: JsonObject) -> Unit,
    private val onNotify: (method: String, params: JsonObject) -> Unit,
    private val onExit: (code: Int, stderr: String) -> Unit,
    private val trace: Trace = Trace(),
) {
    class Err(val code: Long, message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true }
    private val next = AtomicLong(0)
    private val waiting = ConcurrentHashMap<Long, (Result<JsonObject>) -> Unit>()
    private val lock = Any()
    private var write: (String) -> Unit = {}

    fun attach(p: Proc) {
        write = { s ->
            p.stdin.write((s + "\n").toByteArray())
            p.stdin.flush()
        }
        val err = StringBuilder()
        val errThread = thread(name = "$name-err", isDaemon = true) {
            try {
                p.stderr!!.bufferedReader().forEachLine { l ->
                    trace.add(Trace.Kind.ERR, l)
                    synchronized(err) {
                        err.append(l).append('\n')
                        if (err.length > 8000) err.delete(0, err.length - 8000)
                    }
                }
            } catch (_: Exception) {
            }
        }
        thread(name = "$name-out", isDaemon = true) {
            try {
                p.stdout.bufferedReader().forEachLine(::onLine)
            } catch (_: Exception) {
            }
            val code = runBlocking { p.await() }
            errThread.join(1000)
            waiting.keys.toList().forEach { waiting.remove(it)?.invoke(Result.failure(Err(-1, "$name stopped"))) }
            onExit(code, synchronized(err) { err.toString() })
        }
    }

    /** For tests. */
    internal fun attach(sink: (String) -> Unit) {
        write = sink
    }

    internal fun onLine(line: String) {
        trace.add(Trace.Kind.IN, line)
        // One message that cannot be dealt with must not be the last one that is read.
        try {
            take(line)
        } catch (e: Exception) {
            trace.add(Trace.Kind.NOTE, "Could not deal with the message above: $e")
        }
    }

    private fun take(line: String) {
        val m = try {
            json.parseToJsonElement(line).jsonObject
        } catch (_: Exception) {
            return
        }
        val method = m.s("method")
        val id = m["id"]
        when {
            method != null && id != null -> onRequest(id, method, m.o("params"))
            method != null -> onNotify(method, m.o("params"))
            id is JsonPrimitive -> {
                val cb = id.longOrNull?.let { waiting.remove(it) } ?: return
                val e = m["error"] as? JsonObject
                cb(
                    if (e != null) Result.failure(Err((e["code"] as? JsonPrimitive)?.longOrNull ?: 0, e.s("message") ?: "error"))
                    else Result.success(m.o("result")),
                )
            }
        }
    }

    fun call(method: String, params: JsonObject, done: (Result<JsonObject>) -> Unit = {}) {
        val id = next.incrementAndGet()
        waiting[id] = done
        out { put("id", id); put("method", method); put("params", params) }
    }

    fun notify(method: String, params: JsonObject? = null) = out {
        put("method", method)
        if (params != null) put("params", params)
    }

    fun reply(id: JsonElement, result: JsonObject) = out { put("id", id); put("result", result) }

    /** Never leave the other side waiting on something this app does not implement. */
    fun refuse(id: JsonElement, method: String) = out {
        put("id", id)
        putJsonObject("error") { put("code", -32601); put("message", "unsupported: $method") }
    }

    private fun out(body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        val o = buildJsonObject {
            if (versioned) put("jsonrpc", "2.0")
            body()
        }
        val line = o.toString()
        trace.add(Trace.Kind.OUT, line)
        synchronized(lock) {
            try {
                write(line)
            } catch (_: Exception) {
                // The reader thread reports the exit.
            }
        }
    }
}
