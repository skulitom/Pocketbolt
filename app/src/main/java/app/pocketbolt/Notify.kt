package app.pocketbolt

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import app.pocketbolt.chat.Chat
import app.pocketbolt.chat.Item
import app.pocketbolt.control.Control
import app.pocketbolt.control.Lost
import app.pocketbolt.engine.Answer
import app.pocketbolt.runs.Run
import app.pocketbolt.ui.visible

/** Everything the app says while it is not on screen. One notification per chat, replaced as things move on. */
object Notify {
    const val WORK = "work"
    private const val ALERT = "alert"
    private const val DONE = "done"
    private const val LEFT = "usage"

    /** Opens the page about usage, in place of a chat. */
    const val USAGE = "usage"

    /** Opens the settings. */
    const val SETTINGS = "settings"
    private var next = 100

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(WORK, "Working", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(ALERT, "Needs you", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(DONE, "Finished", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(LEFT, "Usage left", NotificationManager.IMPORTANCE_LOW))
    }

    /** Opens the app, at a chat if one is named. */
    fun open(ctx: Context, chat: String = ""): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply {
            // In the data, not an extra: pending intents that differ only in extras are one and the same.
            if (chat.isNotEmpty()) data = Uri.fromParts("pocketbolt", chat, null)
        },
        PendingIntent.FLAG_IMMUTABLE,
    )

    /** A button that does something without opening the app. [unlocked]: only on an unlocked phone. */
    fun action(ctx: Context, label: String, what: String, chat: String, item: String = "", unlocked: Boolean = false): Notification.Action =
        Notification.Action.Builder(
            null as Icon?, label,
            PendingIntent.getBroadcast(
                ctx, 0, Intent(ctx, ActionReceiver::class.java).setAction(what).setData(Uri.fromParts("pocketbolt", "$chat/$item", null)),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        ).apply { if (unlocked && Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true) }.build()

    private fun id(chat: String) = 1000 + (chat.hashCode() and 0xFFFFF)

    fun clear(ctx: Context, chat: String) = ctx.getSystemService(NotificationManager::class.java).cancel(id(chat))

    /** Markdown as it would be read out: no marks, no tables. */
    internal fun plain(s: String): String = s.lineSequence()
        .filterNot { it.trimStart().startsWith("|") || it.trimStart().startsWith("```") || it.trim().matches(Regex("-{3,}")) }
        .map { it.replace(Regex("^\\s*(#{1,6}|>)\\s+"), "").replace(Regex("\\*\\*|__|`"), "").replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1") }
        .joinToString("\n").replace(Regex("\n{2,}"), "\n").trim()

    /**
     * What may be approved from a notification: a command short enough to be seen whole on the one
     * line a folded notification shows. Anything else has to be read in the app first.
     */
    internal fun fits(text: String) = text.isNotBlank() && text.length <= 32 && '\n' !in text

    /** The command comes first: what an agent says about it is no reason to approve it unread. */
    fun run(ctx: Context, c: Chat, r: Run) {
        val shown = visible(r.command)
        post(
            ctx, id(c.meta.id), "Run this command?", shown + (if (r.why.isEmpty()) "" else "\n\n" + r.why), ALERT, open(ctx, c.meta.id),
            listOfNotNull(
                if (fits(shown)) action(ctx, "Run", ActionReceiver.RUN, c.meta.id, r.id, unlocked = true) else null,
                action(ctx, "Skip", ActionReceiver.SKIP, c.meta.id, r.id),
            ),
        )
    }

    fun ask(ctx: Context, c: Chat, a: Item.Ask) {
        val shown = visible(a.detail)
        val plain = a.questions.isEmpty() && a.tool != "ExitPlanMode"
        post(
            ctx, id(c.meta.id), if (a.tool == Chat.PHONE) "Let it control the phone?" else if (plain) "Allow this?" else if (a.questions.isEmpty()) "A plan is ready" else a.questions.first().text,
            if (plain) listOf(shown, if (a.tool == Chat.PHONE && a.title.isNotBlank()) "It says: " + a.title else a.title).filter { it.isNotBlank() }.distinct().joinToString("\n\n") else a.title, ALERT, open(ctx, c.meta.id),
            if (!plain) emptyList() else listOfNotNull(
                // Control of the whole phone is never given from a notification.
                if (fits(shown) && a.tool != Chat.PHONE) action(ctx, "Allow", ActionReceiver.ALLOW, c.meta.id, a.id, unlocked = true) else null,
                action(ctx, "Deny", ActionReceiver.DENY, c.meta.id, a.id),
            ),
        )
    }

    fun finished(ctx: Context, c: Chat, agent: String, error: String?) = post(
        ctx, id(c.meta.id), if (error == null) "$agent is done: ${c.meta.title}" else "$agent stopped: ${c.meta.title}",
        plain(error ?: c.lastWords).take(500), DONE, open(ctx, c.meta.id),
    )

    fun message(ctx: Context, text: String) = post(ctx, next++, "Pocketbolt", text)

    /** Without a sound: nice to know, nothing to do. */
    fun quiet(ctx: Context, text: String) = post(ctx, 3, "Pocketbolt", text, WORK)

    /** Little is left of a limit. One for each, so that a later one replaces it. */
    fun usageLow(ctx: Context, limit: String, title: String, text: String) = post(ctx, lowId(limit), title, text, DONE, open(ctx, USAGE))

    fun noUsageLow(ctx: Context, limit: String) = ctx.getSystemService(NotificationManager::class.java).cancel(lowId(limit))

    private fun lowId(limit: String) = 3_000_000 + (limit.hashCode() and 0xFFFFF)

    /** Stays, and says what is left of each plan. [line] is what it says folded. */
    fun usage(ctx: Context, title: String, line: String, text: String) = post(ctx, 5, title, text, LEFT, open(ctx, USAGE), stays = true, line = line)

    fun noUsage(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(5)

    /** Phone control went off by itself. Said once for each time, and taken back when it is there again. */
    fun control(ctx: Context, lost: Lost?) {
        if (lost == null) return ctx.getSystemService(NotificationManager::class.java).cancel(6)
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val which = "${lost.since} ${lost.stuck}"
        if (prefs.getString("controlTold", "") == which) return
        prefs.edit().putString("controlTold", which).apply()
        post(ctx, 6, lost.title, lost.text, DONE, open(ctx, SETTINGS))
    }

    /** Android's own install question, which an app that is not on screen may only ask through a notification. */
    fun install(ctx: Context, title: String, text: String, confirm: Intent?) =
        post(ctx, 4, title, text, ALERT, confirm?.let { PendingIntent.getActivity(ctx, 4, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) } ?: open(ctx))

    private fun post(
        ctx: Context, id: Int, title: String, text: String, channel: String = ALERT, open: PendingIntent = open(ctx),
        actions: List<Notification.Action> = emptyList(), stays: Boolean = false, line: String = text.lineSequence().firstOrNull().orEmpty(),
    ) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        channels(ctx)
        val n = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(line)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(!stays)
            .setOngoing(stays)
            .setOnlyAlertOnce(stays)
            .setShowWhen(!stays)
            // Each stands alone: Android would otherwise fold a question into the "working" notification.
            .setGroup("n$id")
            .apply { actions.forEach { addAction(it) } }
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }
}

/** The buttons on notifications. Not exported: only this app's own pending intents reach it. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val (chat, item) = i.data?.schemeSpecificPart?.split('/', limit = 2)?.takeIf { it.size == 2 } ?: return
        val s = ctx.appState
        val c = s.chats.firstOrNull { it.meta.id == chat } ?: return
        // Pressed by an agent that had the notifications open, for all that can be told.
        if ((i.action == RUN || i.action == ALLOW) && Control.touchedJustNow) return
        when (i.action) {
            STOP -> c.interrupt()
            RUN -> s.runs.start(item)
            SKIP -> s.runs.dismiss(item)
            ALLOW, DENY -> c.items.firstOrNull { it is Item.Ask && it.id == item && it.answer.isEmpty() && (i.action == DENY || it.tool != Chat.PHONE) }?.let { a ->
                if (i.action == ALLOW) c.answer(a as Item.Ask, Answer.Allow, "Allowed") else c.answer(a as Item.Ask, Answer.Deny("The user declined this."), "Denied")
            }
        }
        Notify.clear(ctx, chat)
    }

    companion object {
        const val STOP = "stop"
        const val RUN = "run"
        const val SKIP = "skip"
        const val ALLOW = "allow"
        const val DENY = "deny"
    }
}
