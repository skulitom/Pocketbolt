package app.pocketbolt

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import app.pocketbolt.chat.Item
import app.pocketbolt.engine.Answer

/**
 * Debug builds, adb only (guarded by DUMP like [DebugExec]): lets a test press this
 * app's own buttons. Events go straight to this app's own windows, so it can reach
 * nothing else on the phone, and nothing while Pocketbolt is not on screen.
 */
class DebugUi : BroadcastReceiver() {
    override fun onReceive(context: Context, i: Intent) {
        val a = top ?: return
        stayAwake(a)
        when (i.getStringExtra("do")) {
            "tap" -> tap(i.getIntExtra("x", -1).toFloat(), i.getIntExtra("y", -1).toFloat())
            "text" -> windows().firstNotNullOfOrNull { it.findFocus() }?.onCreateInputConnection(EditorInfo())
                ?.commitText(i.getStringExtra("text").orEmpty(), 1)
            "clear" -> windows().firstNotNullOfOrNull { it.findFocus() }?.onCreateInputConnection(EditorInfo())
                ?.run { setSelection(0, 0); deleteSurroundingText(0, 100_000) }
            // What is written in the box, sent: with the keyboard up there is no telling where Send is.
            "send" -> a.appState.current?.let { c -> c.draft.let { t -> if (t.isNotBlank()) { c.draft = ""; c.send(t) } } }
            // Answers the question that is open in the chat, as its buttons would.
            "answer" -> a.appState.current?.let { c ->
                c.items.filterIsInstance<Item.Ask>().lastOrNull { it.answer.isEmpty() }?.let { q ->
                    when (i.getStringExtra("as")) {
                        "allow" -> c.answer(q, Answer.Allow, "Allowed")
                        "session" -> if (q.canAllowSession) c.answer(q, Answer.AllowSession, "Allowed, with what follows for 30 minutes")
                        "deny" -> c.answer(q, Answer.Deny("The user declined this."), "Denied")
                    }
                }
            }
            // What each installed CLI says about its plan, asked as the app would.
            "limits" -> kotlin.concurrent.thread {
                val out = java.io.File(a.filesDir, "limits.txt").apply { writeText("") }
                for (x in a.appState.agents.filter { it.installed }) {
                    val t = SystemClock.elapsedRealtime()
                    val l = try { x.spec.limits(a.appState.guest).toString() } catch (e: Exception) { e.toString() }
                    out.appendText("${x.spec.id} ${SystemClock.elapsedRealtime() - t} ms: $l" + System.lineSeparator())
                }
                out.appendText("end" + System.lineSeparator())
            }
            "back" -> (a as? ComponentActivity)?.onBackPressedDispatcher?.onBackPressed()
        }
    }

    private fun windows(): List<View> = WindowInspector.getGlobalWindowViews().reversed()

    private fun tap(x: Float, y: Float) {
        val at = IntArray(2)
        // Menus and dialogs are windows of their own, above the activity's.
        val v = windows().firstOrNull {
            it.getLocationOnScreen(at)
            x >= at[0] && x < at[0] + it.width && y >= at[1] && y < at[1] + it.height
        } ?: return
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, dt: Long) {
            val e = MotionEvent.obtain(t, t + dt, action, x - at[0], y - at[1], 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            v.dispatchTouchEvent(e)
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0)
        Handler(Looper.getMainLooper()).postDelayed({ send(MotionEvent.ACTION_UP, 70) }, 70)
    }

    companion object {
        var top: Activity? = null
        private val main = Handler(Looper.getMainLooper())
        private var release: Runnable? = null

        /** A phone that locks mid-test cannot be tested. Wears off two minutes after the last test step. */
        private fun stayAwake(a: Activity) {
            release?.let { main.removeCallbacks(it); it.run() }
            a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            release = Runnable { a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                .also { main.postDelayed(it, 120_000) }
        }
    }
}

/** Only here to learn which activity is on screen before anything else runs. */
class DebugInit : ContentProvider() {
    override fun onCreate(): Boolean {
        Demo.startIfAsked(context!!.applicationContext as App)
        (context!!.applicationContext as Application).registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                DebugUi.top = a
            }
            override fun onActivityPaused(a: Activity) { if (DebugUi.top === a) DebugUi.top = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
        return true
    }

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
