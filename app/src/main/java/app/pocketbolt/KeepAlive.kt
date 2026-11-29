package app.pocketbolt

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Foreground service, up only while an agent or a command is working. The CPU is kept on
 * only while there is work for it: a card that waits for a tap may wait all night.
 */
class KeepAlive : Service() {
    private var lock: PowerManager.WakeLock? = null
    private var taken = 0L
    private var title = ""

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        Notify.channels(this)
        title = titleNow
        startForeground(1, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE.takeIf { android.os.Build.VERSION.SDK_INT >= 34 } ?: 0)
        service = this
        sync()
        return START_NOT_STICKY
    }

    private fun note() = Notification.Builder(this, Notify.WORK)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(title)
        .setContentIntent(Notify.open(this))
        .setOngoing(true)
        .build()

    private fun sync() {
        if (title != titleNow) {
            title = titleNow
            getSystemService(NotificationManager::class.java).notify(1, note())
        }
        val now = SystemClock.elapsedRealtime()
        val l = lock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketbolt:work").apply { setReferenceCounted(false) }.also { lock = it }
        when {
            work == Work.WAITING -> {
                if (l.isHeld) l.release()
                taken = 0
            }
            // A command may run for hours. An agent that goes quiet may not hold the CPU for as long.
            taken == 0L || (work == Work.COMMAND && now - taken > HOLD_MS / 2) -> {
                l.acquire(HOLD_MS)
                taken = now
            }
        }
    }

    override fun onDestroy() {
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        service = null
        super.onDestroy()
    }

    /** What keeps the app up, most demanding last. */
    enum class Work { NONE, WAITING, AGENT, COMMAND }

    companion object {
        private const val HOLD_MS = 60 * 60_000L
        private var up = false
        private var work = Work.NONE
        private var service: KeepAlive? = null
        private val titleNow get() = if (work == Work.WAITING) "Pocketbolt is waiting for you" else "Pocketbolt is working"

        fun set(ctx: Context, now: Work) {
            work = now
            val on = now != Work.NONE
            if (on == up) {
                if (on) service?.sync()
                return
            }
            up = on
            val i = Intent(ctx, KeepAlive::class.java)
            try {
                if (on) ctx.startForegroundService(i) else ctx.stopService(i)
            } catch (_: Exception) {
                // Not allowed to start from the background; try again on the next tick.
                up = false
            }
        }
    }
}

object Notify {
    const val WORK = "work"
    private const val ALERT = "alert"
    private var next = 100

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(WORK, "Working", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(ALERT, "Needs you", NotificationManager.IMPORTANCE_HIGH))
    }

    fun open(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
    )

    /** Something waits for a tap. Silent while the app is on screen: the card is right there. */
    fun waiting(ctx: Context, title: String, text: String) {
        if (!ctx.appState.phone.onScreen) post(ctx, 2, title, text)
    }

    fun message(ctx: Context, text: String) = post(ctx, next++, "Pocketbolt", text)

    /** Without a sound: nice to know, nothing to do. */
    fun quiet(ctx: Context, text: String) = post(ctx, 3, "Pocketbolt", text, WORK)

    /** Android's own install question, which an app that is not on screen may only ask through a notification. */
    fun install(ctx: Context, title: String, text: String, confirm: Intent?) =
        post(ctx, 4, title, text, ALERT, confirm?.let { PendingIntent.getActivity(ctx, 4, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) } ?: open(ctx))

    private fun post(ctx: Context, id: Int, title: String, text: String, channel: String = ALERT, open: PendingIntent = open(ctx)) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33
        ) {
            return
        }
        channels(ctx)
        val n = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }
}
