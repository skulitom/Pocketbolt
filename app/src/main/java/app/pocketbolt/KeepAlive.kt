package app.pocketbolt

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

/**
 * Foreground service, up only while an agent or a command is working. The CPU is kept on
 * only while there is work for it: a card that waits for a tap may wait all night.
 */
class KeepAlive : Service() {
    private var lock: PowerManager.WakeLock? = null
    private var taken = 0L
    private var shown = Now()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        Notify.channels(this)
        shown = now
        startForeground(1, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE.takeIf { android.os.Build.VERSION.SDK_INT >= 34 } ?: 0)
        service = this
        sync()
        return START_NOT_STICKY
    }

    private fun note() = Notification.Builder(this, Notify.WORK)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(shown.title)
        .setContentText(shown.text)
        .setContentIntent(Notify.open(this, shown.chat))
        .setOngoing(true)
        .setGroup("work")
        .setOnlyAlertOnce(true)
        .setShowWhen(shown.since > 0)
        .apply {
            if (shown.since > 0) setWhen(shown.since).setUsesChronometer(true)
            if (shown.chat.isNotEmpty()) addAction(Notify.action(this@KeepAlive, "Stop", ActionReceiver.STOP, shown.chat))
        }
        .build()

    private fun sync() {
        if (shown != now) {
            shown = now
            getSystemService(NotificationManager::class.java).notify(1, note())
        }
        val t = SystemClock.elapsedRealtime()
        val l = lock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketbolt:work").apply { setReferenceCounted(false) }.also { lock = it }
        when {
            work == Work.WAITING -> {
                if (l.isHeld) l.release()
                taken = 0
            }
            // A command may run for hours. An agent that goes quiet may not hold the CPU for as long.
            taken == 0L || (work == Work.COMMAND && t - taken > HOLD_MS / 2) -> {
                l.acquire(HOLD_MS)
                taken = t
            }
        }
    }

    override fun onDestroy() {
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        service = null
        super.onDestroy()
    }

    /** What the notification says. [chat]: the one chat it is about, if it is one. */
    data class Now(val title: String = "Pocketbolt", val text: String = "", val chat: String = "", val since: Long = 0)

    /** What keeps the app up, most demanding last. */
    enum class Work { NONE, WAITING, AGENT, COMMAND }

    companion object {
        private const val HOLD_MS = 60 * 60_000L
        private var up = false
        private var work = Work.NONE
        private var service: KeepAlive? = null
        private var now = Now()

        fun set(ctx: Context, w: Work, says: Now) {
            work = w
            now = says
            val on = w != Work.NONE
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
