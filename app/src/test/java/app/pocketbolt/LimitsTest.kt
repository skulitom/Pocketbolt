package app.pocketbolt

import app.pocketbolt.engine.ClaudeParser
import app.pocketbolt.engine.CodexMap
import app.pocketbolt.engine.EngineEvent
import app.pocketbolt.engine.Limit
import app.pocketbolt.engine.Limits
import app.pocketbolt.engine.LimitsOf
import app.pocketbolt.engine.Say
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

class LimitsTest {
    private fun j(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private val now = Instant.parse("2026-11-30T18:40:00Z").toEpochMilli()
    private fun at(s: String) = Instant.parse(s).toEpochMilli()

    /** Recorded from claude 2.1.332, shortened. */
    private val claude = """{"session":{"total_cost_usd":0},"subscription_type":"max","rate_limits_available":true,"rate_limits":{"five_hour":null,"seven_day":{"utilization":50,"resets_at":"2026-12-04T16:00:00.165678+00:00","limit_dollars":null},"seven_day_oauth_apps":null,"seven_day_opus":null,"seven_day_sonnet":null,"extra_usage":{"is_enabled":false,"utilization":null},"limits":[{"kind":"weekly_all","percent":50},{"kind":"weekly_scoped","percent":49}],"model_scoped":[{"display_name":"Fable","utilization":49,"resets_at":"2026-12-04T16:00:00.165804+00:00"}]},"behaviors":null}"""

    @Test fun claudeReport() {
        val l = LimitsOf.claude(j(claude), now)!!
        assertEquals("Max", l.plan)
        assertEquals(listOf("seven_day", "model:fable"), l.all.map { it.id })
        assertEquals("50%", Say.percent(l.all[0].left(now)))
        assertEquals("51%", Say.percent(l.all[1].left(now)))
        assertEquals("Week, Fable", Say.name(l.all[1]))
        assertEquals(at("2026-12-04T16:00:00.165Z"), l.all[0].resets)
        assertTrue(l.notes.isEmpty())
    }

    @Test fun claudeWithEverything() {
        val l = LimitsOf.claude(
            j("""{"subscription_type":"team","rate_limits_available":true,"rate_limits":{"five_hour":{"utilization":12.5,"resets_at":"2026-11-30T20:00:00Z"},"seven_day":{"utilization":1,"resets_at":null},"seven_day_opus":{"utilization":3,"resets_at":"2026-12-04T16:00:00Z"},"seven_day_sonnet":{"utilization":null},"model_scoped":[{"display_name":"Opus","utilization":3},{"display_name":"Fable","utilization":null}],"extra_usage":{"is_enabled":true,"utilization":7.4}}}"""),
            now,
        )!!
        assertEquals(listOf("five_hour", "seven_day", "seven_day_opus"), l.all.map { it.id })
        assertEquals("88%", Say.percent(l.all[0].left(now)))
        assertEquals(listOf("Extra usage is on, 7% of its monthly limit used."), l.notes)
    }

    @Test fun claudeWithoutASubscription() {
        val l = LimitsOf.claude(j("""{"subscription_type":null,"rate_limits_available":false,"rate_limits":null}"""), now)!!
        assertTrue(l.all.isEmpty() && l.plan.isEmpty())
        assertEquals(1, l.notes.size)
    }

    /** The usage service is asked too often, or away: what is known is not to be replaced by nothing. */
    @Test fun claudeThatCouldNotFindOut() {
        assertNull(LimitsOf.claude(j("""{"subscription_type":"max","rate_limits_available":true,"rate_limits":null}"""), now))
        assertTrue(ClaudeParser().parse("""{"type":"control_response","response":{"subtype":"success","request_id":"u","response":{"subscription_type":"max","rate_limits_available":true,"rate_limits":null}}}""").events.isEmpty())
    }

    @Test fun claudeParserTellsTheAnswersApart() {
        val ev = ClaudeParser().parse("""{"type":"control_response","response":{"subtype":"success","request_id":"u","response":$claude}}""").events
        assertEquals("Max", (ev.single() as EngineEvent.Usage).whole!!.plan)
        assertTrue(ClaudeParser().parse("""{"type":"control_response","response":{"subtype":"error","request_id":"u","error":"get_usage is not supported in this context"}}""").events.isEmpty())
    }

    @Test fun claudeEvents() {
        val both = ClaudeParser().parse("""{"type":"rate_limit_event","rate_limit_info":{"status":"allowed","resetsAt":1796150000,"rateLimitType":"five_hour","unifiedWindows":{"five_hour":{"utilization":0.31,"resetsAt":1796150000},"seven_day":{"utilization":0.5,"resetsAt":1796400000}}}}""").events
        assertEquals(listOf(0.31, 0.5), (both.single() as EngineEvent.Usage).some.map { it.used })
        val hit = ClaudeParser().parse("""{"type":"rate_limit_event","rate_limit_info":{"status":"rejected","resetsAt":1795962789,"rateLimitType":"five_hour"}}""").events
        assertEquals(1.0, (hit[0] as EngineEvent.Usage).some.single().used, 0.0)
        assertTrue(hit[1] is EngineEvent.Notice)
        assertTrue(ClaudeParser().parse("""{"type":"rate_limit_event","rate_limit_info":{"status":"allowed"}}""").events.isEmpty())
        assertTrue("a per-model one is left to the report, which knows its name", ClaudeParser().parse("""{"type":"rate_limit_event","rate_limit_info":{"status":"allowed_warning","rateLimitType":"seven_day_opus","utilization":0.9}}""").events.isEmpty())
    }

    /** Recorded from codex 0.172.0. */
    @Test fun codexReport() {
        val l = LimitsOf.codex(
            j("""{"ordinaryUsageAllowed":true,"rateLimits":{"limitId":"codex","limitName":null,"normalModelSlug":null,"primary":{"usedPercent":28,"windowDurationMins":10080,"resetsAt":1796608067},"secondary":null,"credits":{"hasCredits":false,"unlimited":false,"balance":"0"},"planType":"pro","rateLimitReachedType":null},"rateLimitsByLimitId":{"codex":{"limitId":"codex","limitName":null,"normalModelSlug":null,"primary":{"usedPercent":28,"windowDurationMins":10080,"resetsAt":1796608067},"secondary":null,"planType":"pro"}},"rateLimitResetCredits":{"availableCount":2,"credits":null},"rateLimitUpsell":null}"""),
            now,
        )
        assertEquals("Pro", l.plan)
        assertEquals("codex/10080", l.all.single().id)
        assertEquals("72%", Say.percent(l.all.single().left(now)))
        assertEquals("Week", Say.name(l.all.single()))
        assertEquals(listOf("2 early resets available."), l.notes)
    }

    @Test fun codexWithTwoWindowsAndAnotherBucket() {
        val l = LimitsOf.codex(
            j("""{"rateLimits":{"limitId":"codex","planType":"prolite"},"rateLimitsByLimitId":{"codex":{"limitId":"codex","primary":{"usedPercent":10,"windowDurationMins":300,"resetsAt":1796070000},"secondary":{"usedPercent":40,"windowDurationMins":10080,"resetsAt":1796608067}},"spark":{"limitId":"spark","limitName":"GPT-Spark","primary":{"usedPercent":5,"windowDurationMins":300,"resetsAt":1796070000}}}}"""),
            now,
        )
        assertEquals("Pro Lite", l.plan)
        assertEquals(listOf("5 hours", "Week", "5 hours, GPT-Spark"), l.all.map(Say::name))
        assertEquals(listOf("codex/300", "codex/10080"), l.of("gpt-5.5").map { it.id })
        assertEquals(3, l.of("GPT-Spark high").size)
    }

    @Test fun codexUpdatesChangeOnlyWhatTheyMention() {
        val l = Limits(1, "Pro", listOf(Limit("codex/300", 300, 0.1), Limit("codex/10080", Limit.WEEK, 0.4)), listOf("n"))
        val u = CodexMap.notification("account/rateLimits/updated", j("""{"rateLimits":{"limitId":"codex","primary":{"usedPercent":15,"windowDurationMins":300,"resetsAt":1796070000},"secondary":null}}""")).single() as EngineEvent.Usage
        val m = l.plus(u.some, 99)
        assertEquals(listOf(0.15, 0.4), m.all.map { it.used })
        assertEquals("Pro", m.plan)
        assertEquals(listOf("n"), m.notes)
        assertEquals(99L, m.at)
        assertEquals("only a whole report counts as one", 1L, m.whole)
        assertTrue(CodexMap.notification("account/rateLimits/updated", j("""{"rateLimits":{"limitId":"codex","primary":null}}""")).isEmpty())
    }

    /** Recorded from agy 1.5.20, shortened. */
    private val agy = """{"conversation_id":"","status":"SUCCESS","response":"Gemini Models\tWeekly Limit Remaining\t52%\n","num_turns":0,"command":{"name":"usage","data":{"description":"Within each group, models share a weekly limit and a 5-hour limit.","groups":[{"name":"Gemini Models","description":"Models within this group: Gemini 4 Neon, Gemini 4 Carbon, Orchestrator (Neon), Gemini 3.8 Flash","buckets":[{"id":"gemini-weekly","name":"Weekly Limit Remaining","window":"weekly","remaining_fraction":0.521177351474762,"reset_time":"2026-12-03T10:07:54Z"},{"id":"gemini-5h","name":"Five Hour Limit Remaining","window":"5h","remaining_fraction":0.7256004214286804,"reset_time":"2026-11-30T20:55:08Z"}]},{"name":"Claude and GPT models","description":"Models within this group: Claude Opus 5.5, Claude Sonnet 5.5, GPT-OSS 120B","buckets":[{"id":"3p-weekly","window":"weekly","remaining_fraction":1,"reset_time":"1970-01-01T00:00:00Z"},{"id":"3p-5h","window":"5h","remaining_fraction":1,"reset_time":"1970-01-01T00:00:00Z"}]}]}}}"""

    @Test fun antigravityReport() {
        val l = LimitsOf.antigravity(j(agy), now)!!
        assertEquals(listOf("gemini-5h", "gemini-weekly", "3p-5h", "3p-weekly"), l.all.map { it.id })
        assertEquals(listOf("gemini-5h", "gemini-weekly"), l.windows(now, "Gemini 3.8 Flash (Low)").map { it.id })
        val week = l.all.first { it.id == "gemini-weekly" }
        assertEquals("52%", Say.percent(week.left(now)))
        assertEquals("Week, Gemini Models", Say.name(week))
        assertEquals("wk Gemini", Say.tag(week))
        assertEquals(300, l.all.first { it.id == "gemini-5h" }.minutes)
        assertEquals("a window nothing was used of has no end", 0L, l.all.first { it.id == "3p-5h" }.resets)
        assertEquals(1.0, l.all.first { it.id == "3p-5h" }.left(now), 0.0)
        assertEquals("a short window stands before a long one", listOf(300, Limit.WEEK), l.all.filter { it.group == "Gemini Models" }.map { it.minutes })
    }

    @Test fun antigravityCountsTheGroupOfTheModel() {
        val l = LimitsOf.antigravity(j(agy), now)!!
        assertEquals("gemini-weekly", l.tightest(now, "Gemini 4 Neon (High)")!!.id)
        assertTrue(l.tightest(now, "Claude Opus 5.5 (Medium)")!!.id.startsWith("3p"))
        assertEquals("not knowing which, the least that is left", "gemini-weekly", l.tightest(now, "Something new")!!.id)
    }

    @Test fun antigravityOtherAnswers() {
        assertNull(LimitsOf.antigravity(j("""{"status":"ERROR","error":"not signed in"}"""), now))
        assertNull(LimitsOf.antigravity(j("""{"command":{"name":"model"}}"""), now))
        assertTrue(LimitsOf.antigravity(j("""{"command":{"name":"usage","data":{"groups":[{"name":"G","buckets":[{"id":"x","disabled":true,"remaining_fraction":0.5},{"id":"y","window":"weekly"}]}]}}}"""), now)!!.all.isEmpty())
    }

    @Test fun claudeCountsModelsByName() {
        val l = LimitsOf.claude(j(claude), now)!!
        assertEquals(listOf("seven_day", "model:fable"), l.of("Fable 5.2").map { it.id })
        assertEquals(listOf("seven_day"), l.of("Opus 5.5").map { it.id })
        assertEquals("not knowing which, what counts for all", listOf("seven_day"), l.of("").map { it.id })
    }

    @Test fun aWindowThatEndedIsWhole() {
        val l = Limit("x", 300, 0.97, now - 1)
        assertEquals(1.0, l.left(now), 0.0)
        assertEquals(0.0, Limit("x", 300, 1.2, now + 1).left(now), 0.0)
    }

    @Test fun percents() = assertEquals(
        listOf("100%", "99%", "58%", "29%", "1%", "<1%", "0%"),
        listOf(1.0, 0.999, 1 - 0.42, 1 - 0.71, 0.0101, 0.004, 0.0).map(Say::percent),
    )

    @Test fun windows() = assertEquals(
        listOf("5 hours", "Hour", "Week", "Day", "30 days", "45 minutes", "Limit"),
        listOf(300, 60, 10080, 1440, 43200, 45, 0).map { Limit("x", it, 0.0).window },
    )

    @Test fun times() {
        val zone = TimeZone.getDefault()
        val locale = Locale.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            Locale.setDefault(Locale.UK)
            fun u(s: String) = Say.until(at(s), now)
            assertEquals("in 1 min", u("2026-11-30T18:40:20Z"))
            assertEquals("in 42 min", u("2026-11-30T19:22:00Z"))
            assertEquals("in 2 h 15 min", u("2026-11-30T20:55:08Z"))
            assertEquals("Fri 16:00", u("2026-12-04T16:00:00Z"))
            assertEquals("7 Dec", u("2026-12-07T18:30:00Z"))
            assertEquals("", u("2026-11-30T18:40:00Z"))
            fun a(s: String) = Say.at(at(s), now)
            assertEquals("20:55", a("2026-11-30T20:55:08Z"))
            assertEquals("Tue 02:00", a("2026-12-01T02:00:00Z"))
            assertEquals("not mistaken for today", "7 Dec", a("2026-12-07T18:30:00Z"))
            assertEquals("", Say.at(0, now))
        } finally {
            TimeZone.setDefault(zone)
            Locale.setDefault(locale)
        }
    }

    @Test fun pace() {
        val week = Limit.WEEK * 60_000L
        // Half of the window gone, 80% used: the rest goes in an eighth of it.
        val l = Limit("x", Limit.WEEK, 0.8, now + week / 2)
        assertEquals((now + week / 8).toDouble(), l.runsOut(now).toDouble(), 1000.0)
        assertEquals("it lasts", 0L, Limit("x", Limit.WEEK, 0.4, now + week / 2).runsOut(now))
        assertEquals("too early to tell", 0L, Limit("x", Limit.WEEK, 0.3, now + week * 95 / 100).runsOut(now))
        assertEquals(0L, Limit("x", Limit.WEEK, 1.0, now + week / 2).runsOut(now))
        assertEquals(0L, Limit("x", 0, 0.8, now + week / 2).runsOut(now))
    }

    @Test fun levels() = assertEquals(listOf(0, 1, 1, 2, 2, 3), listOf(0.21, 0.2, 0.06, 0.05, 0.001, 0.0).map(Say::level))

    @Test fun theWidgetShowsWhatThereIsRoomFor() {
        val agents = listOf(UsageWidget.Plan("Claude Code", LimitsOf.claude(j(claude), now)!!, "Opus 5.5"), UsageWidget.Plan("Codex", null), UsageWidget.Plan("Antigravity", LimitsOf.antigravity(j(agy), now), "Gemini 4 Neon (High)"))
        val all = UsageWidget.rows(agents, 20, now)
        assertEquals(listOf("Claude Code", "wk", "wk Fable", "Antigravity"), all.take(4).map { it.label })
        assertEquals(8, all.size)
        val some = UsageWidget.rows(agents, 4, now)
        assertEquals(listOf("Claude Code wk", "Antigravity 5h", " wk"), some.map { it.label + " " + it.tag })
        assertEquals("73%", Say.percent(some[1].left!!))
        val few = UsageWidget.rows(agents, 2, now)
        assertEquals(listOf("Claude Code" to "50%", "Antigravity" to "52%"), few.map { it.label to Say.percent(it.left!!) })
        assertEquals(1, UsageWidget.rows(agents, 0, now).size)
        assertTrue(UsageWidget.rows(listOf(UsageWidget.Plan("Codex", null), UsageWidget.Plan("x", Limits(now))), 5, now).isEmpty())
    }

    @Test fun keptOverARestart() {
        val json = Json { ignoreUnknownKeys = true }
        val l = LimitsOf.antigravity(j(agy), now)!!.plus(listOf(Limit("new", 300, 0.5)), now + 5)
        val back = json.decodeFromString<Limits>(json.encodeToString(Limits.serializer(), l))
        assertEquals(l, back)
        assertEquals(now, back.whole)
    }

    /** Whatever a later version of a CLI sends instead, it must not throw. */
    @Test fun oddAnswers() {
        val r = Random(5)
        val values = listOf("null", "true", "-1", "1e300", "\"x\"", "[]", "{}", "[null]", "[{}]", "\"2026-13-99\"")
        for (s in listOf(claude, agy, """{"rateLimits":{"limitId":"c","primary":{"usedPercent":1,"windowDurationMins":300,"resetsAt":5}}}""")) repeat(1500) {
            val bits = s.split(Regex("(?<=:)(?=[^,{}\\[\\]]+[,}\\]])")).toMutableList()
            val at = r.nextInt(1, bits.size)
            bits[at] = bits[at].replaceFirst(Regex("^(\"[^\"]*\"|[^,}\\]]+)"), java.util.regex.Matcher.quoteReplacement(values.random(r)))
            val o = try { j(bits.joinToString("")) } catch (_: Exception) { return@repeat }
            for (l in listOfNotNull(LimitsOf.claude(o, now), LimitsOf.codex(o, now), LimitsOf.antigravity(o, now))) {
                l.tightest(now, "x")
                l.windows(now, "")
                for (x in l.all) { Say.percent(x.left(now)); Say.until(x.resets, now); Say.name(x); Say.tag(x); x.runsOut(now) }
                UsageWidget.rows(listOf(UsageWidget.Plan("A", l)), 3, now)
            }
            LimitsOf.claudeEvent(o)
            LimitsOf.codexUpdate(o)
        }
    }

    @Test fun nothingIsLeftOutOfAnEmptyPlan() {
        assertNull(Limits(now).tightest(now, "x"))
        assertFalse(Limits(now).of("x").isNotEmpty())
    }
}
