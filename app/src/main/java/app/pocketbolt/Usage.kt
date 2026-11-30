package app.pocketbolt

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketbolt.chat.Chat
import app.pocketbolt.engine.Limit
import app.pocketbolt.engine.Say
import app.pocketbolt.ui.modelName
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What is left of each plan. Asks the CLIs for it when that is worth a request, and shows it outside
 * the app: in the widget, in a notification, and as a warning when little is left. The numbers are the
 * makers' own, for the whole account, so what is used on a computer counts in as well.
 */
class Usage(private val state: AppState) {
    private val app = state.app
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** One CLI is started at a time: each takes a few hundred MB for a moment. */
    private val line = Mutex()
    private val tried = HashMap<String, Long>()

    /** Those whose limits can be shown. */
    val agents get() = state.agents.filter { it.installed && (it.signedIn != false) && (it.ready || it.limits != null) }

    /** Asks for it unless it was asked within [maxAge]. */
    suspend fun refresh(a: Agent, maxAge: Long) = line.withLock {
        val now = System.currentTimeMillis()
        val last = maxOf(a.limits?.whole ?: 0, tried[a.spec.id] ?: 0)
        // An answer it gave before is as good as a check whether it is signed in, which costs a start of its own.
        val may = a.ready || (a.installed && a.signedIn == null && a.limits != null)
        if (!may || now - last < maxAge) return@withLock
        tried[a.spec.id] = now
        a.askLimits()
    }

    fun refreshAll(maxAge: Long) {
        for (a in state.agents) state.scope.launch { refresh(a, maxAge) }
    }

    /** The app came to the screen, or another chat did. */
    fun onScreen() {
        state.scope.launch {
            delay(2500) // what the person came for goes first
            val c = state.current ?: return@launch
            if (state.phone.onScreen && !c.busy) refresh(state.agent(c.meta.engine), MINUTE * 15)
        }
    }

    /** A turn has cost something. */
    fun onTurnEnd(c: Chat) {
        val a = state.agent(c.meta.engine)
        // Asking the process that is there costs next to nothing; starting one for it is for now and then.
        if (System.currentTimeMillis() - (a.limits?.whole ?: 0) < MINUTE || c.askLimits()) return
        state.scope.launch { refresh(a, MINUTE * 10) }
    }

    /** The one limit that matters most to a chat, with its model. */
    fun tightest(c: Chat): Limit? = state.agent(c.meta.engine).let { a -> a.limits?.tightest(System.currentTimeMillis(), modelName(a, c.meta.model)) }

    /** "50% left", for a chat; empty if it is not known. */
    fun brief(c: Chat): String = tightest(c)?.let { Say.percent(it.left(System.currentTimeMillis())) + " left" }.orEmpty()

    // ---- outside the app -------------------------------------------------

    var warn by mutableStateOf(prefs.getBoolean("usageWarn", true))
        private set

    fun putWarn(v: Boolean) {
        warn = v
        prefs.edit().putBoolean("usageWarn", v).apply()
    }

    var pinned by mutableStateOf(prefs.getBoolean("usagePinned", false))
        private set

    fun putPinned(v: Boolean) {
        pinned = v
        prefs.edit().putBoolean("usagePinned", v).apply()
        show()
        schedule()
    }

    /** An agent has said something new. */
    fun changed(a: Agent) {
        warnOf(a)
        show()
    }

    fun show() {
        UsageWidget.update(app, this)
        if (!pinned) return Notify.noUsage(app)
        // Folded, a notification has room for two of them on its first line.
        val s = summary()
        Notify.usage(app, s.take(2).joinToString(" · ").ifEmpty { "Usage left: not known yet" }, s.drop(2).joinToString(" · "), details())
    }

    /** Each agent's tightest limit. */
    private fun summary(): List<String> {
        val now = System.currentTimeMillis()
        return agents.mapNotNull { a -> a.limits?.tightest(now, a.usualModel)?.let { a.spec.label + " " + Say.percent(it.left(now)) } }
    }

    private fun details(): String {
        val now = System.currentTimeMillis()
        return agents.flatMap { a ->
            a.limits?.all.orEmpty().map { l -> "${a.spec.label}, ${Say.name(l)}: ${Say.percent(l.left(now))} left" + (if (l.resets <= now) "" else ", resets " + Say.at(l.resets, now)) }
        }.joinToString("\n")
    }

    /** Once per step down, and again after it has recovered. */
    private fun warnOf(a: Agent) {
        val now = System.currentTimeMillis()
        val edit = prefs.edit()
        // Not about a limit of models that are not being used.
        val models = state.chats.filter { it.meta.engine == a.spec.id && it.alive }.map { modelName(a, it.meta.model) } + a.usualModel
        for (l in a.limits?.let { l -> models.flatMap(l::of).distinct() }.orEmpty()) {
            val key = "usageLevel.${a.spec.id}.${l.id}"
            val was = prefs.getInt(key, 0)
            val level = Say.level(l.left(now))
            if (level == was) continue
            edit.putInt(key, level)
            val id = a.spec.id + l.id
            if (level < was) Notify.noUsageLow(app, id)
            if (level <= was || !warn || state.phone.onScreen) continue
            Notify.usageLow(app, id, "${a.spec.label}: ${if (level == 3) "nothing" else Say.percent(l.left(now))} left", Say.name(l) + Say.at(l.resets, now).let { if (it.isEmpty()) "" else ". Resets $it" })
        }
        edit.apply()
    }

    // ---- while the app is closed -----------------------------------------

    /** Only while something outside the app shows it. */
    fun schedule() = UsageJob.schedule(app, pinned || UsageWidget.placed(app))

    /** For [UsageJob]: everything once, when what is installed and signed in is known. */
    suspend fun refreshForJob(maxAge: Long) {
        val unknown = state.agents.filter { it.installed && it.limits == null }
        unknown.forEach { it.refresh() }
        withTimeoutOrNull(120_000) { while (unknown.any { it.signedIn == null }) delay(300) }
        for (a in state.agents) withTimeoutOrNull(120_000) { refresh(a, maxAge) }
        show()
    }

    fun start() {
        show()
        schedule()
    }

    companion object {
        const val MINUTE = 60_000L
    }
}

/** Keeps the widget and the notification true when the app is closed. */
class UsageJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(p: JobParameters): Boolean {
        val s = appState
        // Nobody needs it by the hour while the battery is being spared.
        if (p.jobId == HOURLY && getSystemService(PowerManager::class.java).isPowerSaveMode) return false
        work = s.scope.launch {
            try {
                s.usage.refreshForJob(if (p.jobId == NOW) 20_000L else Usage.MINUTE * 30)
            } finally {
                jobFinished(p, false)
            }
        }
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean {
        work?.cancel()
        return false
    }

    companion object {
        private const val HOURLY = 2
        private const val NOW = 3

        fun schedule(ctx: Context, on: Boolean) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (!on) return js.cancel(HOURLY)
            if (js.getPendingJob(HOURLY) != null) return
            js.schedule(
                JobInfo.Builder(HOURLY, ComponentName(ctx, UsageJob::class.java)).setPeriodic(60 * Usage.MINUTE)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true).setPersisted(true).build(),
            )
        }

        /** The person pressed refresh on the widget: a broadcast receiver does not get the time this takes. */
        fun now(ctx: Context) {
            val b = JobInfo.Builder(NOW, ComponentName(ctx, UsageJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            if (android.os.Build.VERSION.SDK_INT >= 31) b.setExpedited(true) else b.setOverrideDeadline(0)
            ctx.getSystemService(JobScheduler::class.java).schedule(b.build())
        }
    }
}
