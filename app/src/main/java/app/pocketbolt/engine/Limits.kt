package app.pocketbolt.engine

import app.pocketbolt.guest.Guest
import app.pocketbolt.guest.Proc
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One of the limits of a plan, as its maker's CLI reports it. */
@Serializable
data class Limit(
    /** The same from one report to the next. */
    val id: String,
    /** How long its window is, in minutes; 0: not said. */
    val minutes: Int,
    /** The share that is used. Some makers let it run a little past 1. */
    val used: Double,
    /** When it starts anew; 0: not said, as for a window that nothing has been used of. */
    val resets: Long = 0,
    /** What its maker calls the models that share it; empty: all of them. */
    val group: String = "",
    /** Parts of the names of those models; empty: all of them. */
    val models: List<String> = emptyList(),
) {
    /** The share that is left. A window that has ended since the report is whole again. */
    fun left(now: Long): Double = if (resets in 1..now) 1.0 else (1 - used).coerceIn(0.0, 1.0)

    val window: String
        get() = when {
            minutes <= 0 -> "Limit"
            minutes == WEEK -> "Week"
            minutes == DAY -> "Day"
            minutes % DAY == 0 -> "${minutes / DAY} days"
            minutes % 60 == 0 -> if (minutes == 60) "Hour" else "${minutes / 60} hours"
            else -> "$minutes minutes"
        }

    /** For where there is little room. */
    val short: String get() = if (minutes == WEEK) "wk" else if (minutes > 0 && minutes < DAY) "${minutes / 60}h" else if (minutes > 0) "${minutes / DAY}d" else ""

    fun covers(model: String) = models.isEmpty() || models.any { model.contains(it, ignoreCase = true) }

    /**
     * When it runs out if it goes on being used as it was so far in this window; 0 if that is after it
     * starts anew, or too early to say.
     */
    fun runsOut(asked: Long): Long {
        if (minutes <= 0 || resets <= asked || used !in 0.1..0.999) return 0
        val whole = minutes * 60_000.0
        val gone = whole - (resets - asked)
        if (gone < whole / 10) return 0
        val at = asked + (gone * (1 - used) / used).toLong()
        return if (at < resets) at else 0
    }

    companion object {
        const val DAY = 24 * 60
        const val WEEK = 7 * DAY
    }
}

/** Everything a CLI said about its plan, and when. */
@Serializable
data class Limits(
    val at: Long,
    val plan: String = "",
    val all: List<Limit> = emptyList(),
    val notes: List<String> = emptyList(),
    /** When it last said everything. Later than that, [at] is when it said some of it. */
    val whole: Long = at,
) {
    /** A report that does not say everything: what it does not mention stays as it was. */
    fun plus(more: List<Limit>, at: Long) = copy(at = at, all = sorted(all.filter { o -> more.none { it.id == o.id } } + more))

    /** The limits that count for a model. If none is for it by name, all of them do: better too careful. */
    fun of(model: String): List<Limit> = all.filter { it.covers(model) }.ifEmpty { all }

    /** The one that ends the work with a model first. */
    fun tightest(now: Long, model: String): Limit? = of(model).minByOrNull { it.left(now) }

    /** Of each length of window the one with the least left, the shortest first: usually 5 hours and a week. */
    fun windows(now: Long, model: String): List<Limit> = of(model).groupBy { it.minutes }.values.map { same -> same.minBy { it.left(now) } }.sortedBy { if (it.minutes > 0) it.minutes else Int.MAX_VALUE }

    companion object {
        /** Those for all models first, then each group in the order its maker has them; in each the short windows first. */
        fun sorted(l: List<Limit>): List<Limit> {
            val groups = l.map { it.group }.distinct()
            return l.sortedWith(compareBy({ if (it.group.isEmpty()) -1 else groups.indexOf(it.group) }, { if (it.minutes > 0) it.minutes else Int.MAX_VALUE }, { it.id }))
        }
    }
}

/** How limits are put into words. */
object Say {
    fun percent(left: Double): String = when {
        left <= 0 -> "0%"
        left < 0.01 -> "<1%"
        left >= 1 -> "100%"
        else -> "${Math.round(left * 100).coerceIn(1, 99)}%"
    }

    /** "in 42 min", "in 5 h 12 min", "Fri 16:00"; empty if there is nothing to say. */
    fun until(t: Long, now: Long): String = when {
        t <= now -> ""
        t - now < 60 * 60_000L -> "in ${((t - now) / 60_000).coerceAtLeast(1)} min"
        t - now < 24 * 60 * 60_000L -> "in ${(t - now) / 3_600_000} h ${(t - now) / 60_000 % 60} min"
        else -> day(t, now)
    }

    /** The same as an hour or a day, for what stays on the screen while time goes on. */
    fun at(t: Long, now: Long): String = when {
        t <= 0 -> ""
        write("yyyyMMdd", t) == write("yyyyMMdd", now) -> clock(t)
        else -> day(t, now)
    }

    /** Close to a week away, the name of the day would be taken for today's. */
    private fun day(t: Long, now: Long) = write(if (t - now > 6 * 24 * 60 * 60_000L) "d MMM" else "EEE HH:mm", t)

    fun clock(t: Long) = write("HH:mm", t)

    private fun write(how: String, t: Long): String = java.text.SimpleDateFormat(how, java.util.Locale.getDefault()).format(java.util.Date(t))

    /** "5 hours", "Week, Fable", "Week, Gemini Models". */
    fun name(l: Limit) = l.window + if (l.group.isEmpty()) "" else ", " + l.group

    /** Short enough for a widget or a chip. */
    fun tag(l: Limit) = listOf(l.short, l.group.removeSuffix(" Models").removeSuffix(" models")).filter { it.isNotEmpty() }.joinToString(" ")

    /** How worried to be: 0 fine, 1 little left, 2 very little, 3 none. */
    fun level(left: Double) = if (left <= 0.0) 3 else if (left <= 0.05) 2 else if (left <= 0.2) 1 else 0
}

/** What each CLI says about its plan -> [Limits]. Pure, so it is unit-tested on recorded answers. */
internal object LimitsOf {
    private fun JsonObject.num(k: String): Double? = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.list(k: String): JsonArray = this[k] as? JsonArray ?: JsonArray(emptyList())

    private fun time(s: String?): Long = try {
        OffsetDateTime.parse(s.orEmpty()).toInstant().toEpochMilli().coerceAtLeast(0)
    } catch (_: Exception) {
        try {
            Instant.parse(s.orEmpty()).toEpochMilli().coerceAtLeast(0)
        } catch (_: Exception) {
            0
        }
    }

    private fun title(s: String) = s.split('_', ' ').filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    // ---- Claude Code: the control request "get_usage" --------------------

    const val CLAUDE_MARK = "rate_limits_available"

    /** The answer to get_usage. Utilization is in percent there. Null if it could not find out: what it said before still holds. */
    fun claude(r: JsonObject, now: Long): Limits? {
        if (r.b(CLAUDE_MARK) && r["rate_limits"] !is JsonObject) return null
        val l = r.o("rate_limits")
        val out = ArrayList<Limit>()
        fun window(key: String, minutes: Int, model: String = "") {
            val w = l.o(key)
            val used = w.num("utilization") ?: return
            out += Limit(key, minutes, used / 100, time(w.s("resets_at")), model, if (model.isEmpty()) emptyList() else listOf(model))
        }
        window("five_hour", 300)
        window("seven_day", Limit.WEEK)
        window("seven_day_opus", Limit.WEEK, "Opus")
        window("seven_day_sonnet", Limit.WEEK, "Sonnet")
        for (e in l.list("model_scoped")) {
            val m = e as? JsonObject ?: continue
            val name = m.s("display_name") ?: continue
            if (out.any { it.group.equals(name, ignoreCase = true) }) continue
            out += Limit("model:" + name.lowercase(), Limit.WEEK, (m.num("utilization") ?: continue) / 100, time(m.s("resets_at")), name, listOf(name))
        }
        val extra = l.o("extra_usage")
        val notes = listOfNotNull(
            if (r[CLAUDE_MARK] != null && !r.b(CLAUDE_MARK)) "Not a subscription: there are no plan limits." else null,
            if (!extra.b("is_enabled")) null
            else "Extra usage is on" + (extra.num("utilization")?.let { ", ${it.toInt()}% of its monthly limit used." } ?: "."),
        )
        return Limits(now, title(r.s("subscription_type").orEmpty()), Limits.sorted(out), notes)
    }

    /** What comes along with an answer of the model. Utilization is a share there, and times are in seconds. */
    fun claudeEvent(i: JsonObject): List<Limit> {
        val windows = mapOf("five_hour" to 300, "seven_day" to Limit.WEEK)
        val out = LinkedHashMap<String, Limit>()
        for ((k, minutes) in windows) {
            val w = i.o("unifiedWindows").o(k)
            out[k] = Limit(k, minutes, w.num("utilization") ?: continue, ((w.num("resetsAt") ?: 0.0) * 1000).toLong())
        }
        val type = i.s("rateLimitType")
        val minutes = windows[type]
        if (type != null && minutes != null && type !in out) {
            val used = if (i.s("status") == "rejected") 1.0 else i.num("utilization")
            if (used != null) out[type] = Limit(type, minutes, used, ((i.num("resetsAt") ?: 0.0) * 1000).toLong())
        }
        return out.values.toList()
    }

    // ---- Codex: account/rateLimits/read and /updated ---------------------

    private fun codexWindows(s: JsonObject): List<Limit> {
        val bucket = s.s("limitId") ?: "codex"
        val name = s.s("limitName").orEmpty()
        val group = if (bucket == "codex") "" else name.ifEmpty { title(bucket) }
        val models = if (bucket == "codex") emptyList() else listOfNotNull(name.ifEmpty { bucket }, s.s("normalModelSlug")).distinct()
        return listOf("primary", "secondary").mapNotNull { k ->
            val w = s[k] as? JsonObject ?: return@mapNotNull null
            val minutes = w.i("windowDurationMins")
            Limit("$bucket/" + if (minutes > 0) "$minutes" else k, minutes, (w.num("usedPercent") ?: return@mapNotNull null) / 100, ((w.num("resetsAt") ?: 0.0) * 1000).toLong().coerceAtLeast(0), group, models)
        }
    }

    fun codex(r: JsonObject, now: Long): Limits {
        val by = r.o("rateLimitsByLimitId").values.mapNotNull { it as? JsonObject }
        val all = by.ifEmpty { listOf(r.o("rateLimits")) }
        val main = r.o("rateLimits")
        val resets = r.o("rateLimitResetCredits").i("availableCount")
        val credits = main.o("credits")
        val notes = listOfNotNull(
            if (resets > 0) (if (resets == 1) "1 early reset available." else "$resets early resets available.") else null,
            if (credits.b("unlimited")) "Unlimited credits." else if (credits.b("hasCredits")) "Credits: ${credits.s("balance").orEmpty()}" else null,
        )
        return Limits(now, codexPlan(main.s("planType").orEmpty()), Limits.sorted(all.flatMap(::codexWindows).distinctBy { it.id }), notes)
    }

    fun codexUpdate(p: JsonObject): List<Limit> = codexWindows(p.o("rateLimits"))

    private fun codexPlan(s: String) = when {
        s == "unknown" -> ""
        s == "prolite" -> "Pro Lite"
        s == "promax" -> "Pro Max"
        s.startsWith("self_serve_business") -> "Business"
        s.startsWith("ent") -> "Enterprise"
        else -> title(s)
    }

    // ---- Antigravity: agy -p /usage --output-format json -----------------

    /** Null if this is not that answer. */
    fun antigravity(r: JsonObject, now: Long): Limits? {
        val cmd = r["command"] as? JsonObject ?: return null
        if (cmd.s("name") != "usage") return null
        val out = ArrayList<Limit>()
        for (e in cmd.o("data").list("groups")) {
            val g = e as? JsonObject ?: continue
            val name = g.s("name").orEmpty()
            val models = g.s("description").orEmpty().substringAfter(':', "").split(',').map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }
            for (x in g.list("buckets")) {
                val b = x as? JsonObject ?: continue
                if (b.b("disabled")) continue
                val left = b.num("remaining_fraction") ?: continue
                val minutes = when (val w = b.s("window").orEmpty()) {
                    "weekly" -> Limit.WEEK
                    "daily" -> Limit.DAY
                    else -> Regex("(\\d+)([mhd])").matchEntire(w)?.let { m -> m.groupValues[1].toInt() * mapOf("m" to 1, "h" to 60, "d" to Limit.DAY).getValue(m.groupValues[2]) } ?: 0
                }
                out += Limit(b.s("id") ?: "$name/$minutes", minutes, 1 - left, time(b.s("reset_time")), name, models)
            }
        }
        return Limits(now, "", Limits.sorted(out))
    }
}

/**
 * The session of a process that was only started to be asked something. It gets nothing done on the
 * phone: one that finds itself signed out would otherwise open its sign-in page, out of the blue.
 */
internal const val PROBE = "probe"

/** It answered, but not what was asked: there is no point in waiting for more. */
internal val NOTHING_SAID = Limits(0)

/**
 * Starts a CLI just to ask it something: writes [lines], and reads what it prints until [pick] finds
 * the answer. Null if none came in time. Blocking; the process is gone afterwards.
 */
internal fun Guest.probe(argv: List<String>, env: Map<String, String>, lines: List<String>, ms: Long, pick: (JsonObject) -> Limits?): Limits? {
    val json = Json { ignoreUnknownKeys = true }
    val p = Proc.start(linux(argv, env = env + ("POCKETBOLT_SESSION" to PROBE)))
    val found = CompletableFuture<Limits?>()
    thread(name = "probe-err", isDaemon = true) {
        try {
            p.stderr?.use { s -> ByteArray(4096).let { b -> while (s.read(b) >= 0) Unit } }
        } catch (_: Exception) {
        }
    }
    thread(name = "probe-out", isDaemon = true) {
        try {
            p.stdout.bufferedReader().useLines { all ->
                for (line in all) {
                    val m = try {
                        json.parseToJsonElement(line).jsonObject
                    } catch (_: Exception) {
                        continue
                    }
                    val t = pick(m) ?: continue
                    found.complete(t)
                    break
                }
            }
        } catch (_: Exception) {
        }
        found.complete(null)
    }
    return try {
        for (l in lines) p.stdin.write((l + "\n").toByteArray())
        p.stdin.flush()
        // One that was given nothing to read would otherwise wait for it.
        if (lines.isEmpty()) p.stdin.close()
        found.get(ms, TimeUnit.MILLISECONDS)?.takeIf { it !== NOTHING_SAID }
    } catch (_: Exception) {
        null
    } finally {
        p.stop()
        try {
            p.stdin.close()
        } catch (_: Exception) {
        }
    }
}
