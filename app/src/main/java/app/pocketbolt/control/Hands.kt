package app.pocketbolt.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Phone control without a computer: Android's accessibility service, which the person turns on once,
 * on the phone, and which stays on over restarts. It reads the screen and touches it, as a person
 * would. It does nothing by itself: only [PhoneTools] calls it, after asking.
 *
 * It never works Pocketbolt's own windows, and never types into a password field.
 */
class Hands : AccessibilityService() {
    val overlay by lazy { Overlay(this) }

    override fun onServiceConnected() {
        Control.handsAre(this)
    }

    override fun onUnbind(i: android.content.Intent?): Boolean {
        gone()
        return false
    }

    override fun onDestroy() {
        gone()
        super.onDestroy()
    }

    private fun gone() {
        overlay.hide()
        if (Control.hands === this) Control.handsAre(null)
    }

    // What happens on the screen is not followed. It is looked at when an agent looks.
    override fun onAccessibilityEvent(e: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    val locked: Boolean get() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    // ---- looking ---------------------------------------------------------

    internal class Win(val pkg: String, val top: Node, val info: AccessibilityWindowInfo)

    /** Topmost first. Not Pocketbolt's own, unless asked for, and not the status bar or the keyboard. */
    internal fun windows(all: Boolean = false): List<Win> {
        val screen = resources.displayMetrics
        return windows.sortedByDescending { it.layer }.mapNotNull { w ->
            val root = w.root ?: return@mapNotNull null
            val pkg = root.packageName?.toString().orEmpty()
            if (!all) {
                if (pkg == packageName || w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@mapNotNull null
                val r = Rect().also(w::getBoundsInScreen)
                if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM && r.height() < screen.heightPixels / 4) return@mapNotNull null
            }
            Win(pkg, node(root, null, intArrayOf(0)) ?: return@mapNotNull null, w)
        }
    }

    private fun node(i: AccessibilityNodeInfo, parent: Node?, count: IntArray): Node? {
        if (count[0]++ > MAX_NODES) return null
        val r = Rect().also(i::getBoundsInScreen)
        // A field's dots say how long a password is.
        val text = if (i.isPassword) "" else i.text?.toString().orEmpty().ifEmpty { if (i.isEditable) i.hintText?.toString().orEmpty() else "" }
        val n = Node(
            mapOf(
                "class" to i.className?.toString().orEmpty(), "package" to i.packageName?.toString().orEmpty(), "text" to text.take(400),
                "content-desc" to i.contentDescription?.toString().orEmpty().take(400), "state" to i.stateDescription?.toString().orEmpty().take(100),
                "clickable" to "${i.isClickable}", "checkable" to "${i.isCheckable}", "checked" to "${i.isChecked}", "editable" to "${i.isEditable}",
                "long-clickable" to "${i.isLongClickable}", "scrollable" to "${i.isScrollable}", "password" to "${i.isPassword}", "focused" to "${i.isFocused}",
                "selected" to "${i.isSelected}", "enabled" to "${i.isEnabled}", "bounds" to "[${r.left},${r.top}][${r.right},${r.bottom}]",
            ),
            parent,
        )
        for (k in 0 until i.childCount) {
            val c = i.getChild(k) ?: continue
            if (c.isVisibleToUser) node(c, n, count)?.let { n.kids += it }
        }
        return n
    }

    /** What is at a point of the screen. */
    internal class Spot(val pkg: String, val label: String, val window: String, val password: Boolean) {
        override fun equals(other: Any?) = other is Spot && other.pkg == pkg && other.label == label
        override fun hashCode() = pkg.hashCode() * 31 + label.hashCode()
    }

    internal fun spot(x: Int, y: Int): Spot? {
        val w = windows(all = true).firstOrNull { it.top.has(x, y) && Rect().also(it.info::getBoundsInScreen).contains(x, y) } ?: return null
        val n = ScreenText.at(listOf(w.top), x, y)
        return Spot(w.pkg, ScreenText.label(n), ScreenText.all(listOf(w.top)).take(6000), n?.yes("password") == true)
    }

    /** A picture of the screen, or null. Windows that their app marked as secure are black. */
    suspend fun picture(): Bitmap? {
        val got = CompletableDeferred<Bitmap?>()
        takeScreenshot(
            Display.DEFAULT_DISPLAY, mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(s: ScreenshotResult) {
                    val b = Bitmap.wrapHardwareBuffer(s.hardwareBuffer, s.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    s.hardwareBuffer.close()
                    got.complete(b)
                }

                override fun onFailure(code: Int) {
                    got.complete(null)
                }
            },
        )
        return withTimeoutOrNull(5_000) { got.await() }
    }

    // ---- touching --------------------------------------------------------

    /** From one point to another, or on one point. False if Android did not let it through. */
    suspend fun stroke(x: Int, y: Int, x2: Int = x, y2: Int = y, ms: Long = 60): Boolean {
        val done = CompletableDeferred<Boolean>()
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()); if (x != x2 || y != y2) lineTo(x2.toFloat(), y2.toFloat()) }
        Control.touching()
        val sent = dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    done.complete(true)
                }

                override fun onCancelled(g: GestureDescription?) {
                    done.complete(false)
                }
            },
            null,
        )
        val ok = sent && withTimeoutOrNull(ms + 4_000) { done.await() } == true
        Control.touching()
        return ok
    }

    /** Null if it was typed, or why not. */
    fun type(text: String, enter: Boolean): String? {
        val f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (f == null || !f.isEditable) return "No text field has the focus. Tap one first."
        if (f.packageName == packageName) return OWN
        if (f.isPassword) return "That is a password field. The user types there, not you."
        Control.touching()
        if (!f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })) return "That field does not take text."
        if (enter) f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return null
    }

    /** What the focused field is called, and whether it may be typed into. */
    internal fun field(): Pair<String, String>? = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
        ?.let { it.packageName?.toString().orEmpty() to (it.hintText ?: it.contentDescription ?: it.viewIdResourceName?.substringAfterLast('/') ?: "a text field").toString() }

    fun key(name: String): Boolean {
        Control.touching()
        return performGlobalAction(KEYS[name] ?: return false)
    }

    companion object {
        private const val MAX_NODES = 4_000
        const val OWN = "That is Pocketbolt itself, which you cannot work from here. Open the app you need first."
        val KEYS = mapOf(
            "back" to GLOBAL_ACTION_BACK, "home" to GLOBAL_ACTION_HOME, "recents" to GLOBAL_ACTION_RECENTS,
            "notifications" to GLOBAL_ACTION_NOTIFICATIONS, "quick_settings" to GLOBAL_ACTION_QUICK_SETTINGS,
        )
    }
}
