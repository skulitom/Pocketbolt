package app.pocketbolt.control

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.pocketbolt.ui.visible

/**
 * What the person sees of an agent that is at work in other apps: a strip at the top of the screen
 * that says so, with Stop, and the question whether it may go on, with the app they are looking at
 * still behind it.
 */
class Overlay(private val service: Hands) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var strip: View? = null
    private var card: View? = null
    private var said = ""
    private var onStop = {}
    private val fade = Runnable { hideStrip() }

    /** An agent did something just now. Goes away by itself when it does no more. */
    fun working(text: String, stop: () -> Unit) = main.post {
        main.removeCallbacks(fade)
        main.postDelayed(fade, STRIP_MS)
        // Not built anew at every step: a finger may be on its way to Stop.
        onStop = stop
        if (strip != null && said == text) return@post
        hideStrip()
        said = text
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(BACK, 14)
            setPadding(px(12), px(2), px(4), px(2))
            addView(label(text, 12.5f, TEXT).apply { maxLines = 1 })
            addView(button("Stop", AMBER, px(14), px(6), always = true) { hideStrip(); onStop() })
        }
        strip = show(row, Gravity.TOP or Gravity.CENTER_HORIZONTAL, WindowManager.LayoutParams.WRAP_CONTENT)
    }

    /** [detail] is what will happen, in Pocketbolt's words; [says] is what the agent says about it. */
    fun ask(title: String, detail: String, says: String, choices: List<Pair<String, () -> Unit>>) = main.post {
        hideCard()
        val box = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(BACK, 22)
            setPadding(px(18), px(16), px(18), px(12))
            addView(label(title, 15.5f, TEXT).apply { paint.isFakeBoldText = true })
            addView(label(visible(detail), 14f, TEXT).apply { setPadding(0, px(8), 0, 0); maxHeight = px(220); movementMethod = ScrollingMovementMethod() })
            if (says.isNotBlank()) addView(label("It says: " + says.take(300), 13f, DIM).apply { setPadding(0, px(8), 0, 0); maxLines = 4 })
            addView(
                LinearLayout(service).apply {
                    setPadding(0, px(10), 0, 0)
                    choices.forEachIndexed { i, (text, act) ->
                        val b = button(text, if (i == 0) ON_GREEN else TEXT, px(18), px(11)) { hideCard(); act() }
                        b.background = rounded(if (i == 0) GREEN else BACK, 22)
                        addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = px(8) })
                    }
                },
            )
        }
        card = show(box, Gravity.BOTTOM, WindowManager.LayoutParams.MATCH_PARENT)
    }

    fun answered() = main.post { hideCard() }

    fun hide() = main.post {
        hideStrip()
        hideCard()
    }

    private fun hideStrip() {
        strip?.let { runCatching { wm.removeView(it) } }
        strip = null
    }

    private fun hideCard() {
        card?.let { runCatching { wm.removeView(it) } }
        card = null
    }

    private fun show(v: View, where: Int, width: Int): View? = try {
        val p = WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = where
            if (where and Gravity.BOTTOM == Gravity.BOTTOM) y = px(30)
        }
        wm.addView(v, p)
        v
    } catch (_: Exception) {
        null
    }

    private fun label(text: String, size: Float, color: Int) = TextView(service).apply {
        this.text = text
        textSize = size
        setTextColor(color)
    }

    /** Only a finger presses these: not what an agent injects, and not while a touch of its own is under way. [always]: whatever presses it. */
    @SuppressLint("ClickableViewAccessibility")
    private fun button(text: String, color: Int, h: Int, v: Int, always: Boolean = false, act: () -> Unit) = label(text, 14f, color).apply {
        paint.isFakeBoldText = true
        setPadding(h, v, h, v)
        isClickable = true
        if (!always) setOnTouchListener { _, e -> Control.touchedJustNow || Control.injected(e.deviceId) || e.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 }
        setOnClickListener { act() }
    }

    private fun rounded(color: Int, r: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = px(r).toFloat()
        setStroke(px(1), LINE)
    }

    private fun px(dp: Int) = (dp * service.resources.displayMetrics.density).toInt()

    private companion object {
        const val STRIP_MS = 12_000L
        val BACK = Color.rgb(0x17, 0x21, 0x1E)
        val LINE = Color.rgb(0x2A, 0x38, 0x33)
        val TEXT = Color.rgb(0xE3, 0xEA, 0xE6)
        val DIM = Color.rgb(0x9D, 0xB0, 0xA8)
        val GREEN = Color.rgb(0x5F, 0xD0, 0xA5)
        val ON_GREEN = Color.rgb(0x05, 0x28, 0x1B)
        val AMBER = Color.rgb(0xE0, 0xB3, 0x6A)
    }
}
