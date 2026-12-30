package dev.shuttermate.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import dev.shuttermate.settings.Settings
import kotlin.math.abs

enum class Tone(val color: Int) {
    NEUTRAL(0xFF9AA0A6.toInt()),
    BAD(0xFFFF6B6B.toInt()),
    MEH(0xFFFFC94D.toInt()),
    GOOD(0xFF5BD38A.toInt()),
}

data class PillState(
    val text: String,
    val tone: Tone = Tone.NEUTRAL,
    val busy: Boolean = false,
    /** Shrink to just the dot (e.g. not looking at a camera). */
    val collapsed: Boolean = false,
)

/**
 * The floating advice pill. Plain Views in a TYPE_APPLICATION_OVERLAY window; touches outside the
 * pill pass straight through. Drag to move (snaps to top/bottom edge), tap = pause/resume,
 * long-press = analyze now. All methods must be called on the main thread.
 */
class OverlayPill(
    private val context: Context,
    private val settings: Settings,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val screen = wm.maximumWindowMetrics.bounds
    private val handler = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * density).toInt()

    /** Where the pill is on screen (px), read from the capture thread to mask it out of frames. */
    @Volatile var screenRect: Rect? = null
        private set

    private var state = PillState("")
    private var attached = false

    private val dotBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val dot = View(context).apply { background = dotBg }
    private val text = TextView(context).apply {
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 15f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = (screen.width() * 0.72f).toInt()
    }
    private val spinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
        indeterminateTintList = ColorStateList.valueOf(0xCCFFFFFF.toInt())
        visibility = View.GONE
    }
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(0xF2000000.toInt())
            setStroke(dp(1), 0x664DA3FF)
        }
        elevation = dp(6).toFloat()
        addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)))
        addView(text, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        addView(spinner, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(10) })
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refreshRect() }
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = (if (settings.pillAtTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        y = settings.pillOffset.takeIf { it >= 0 } ?: defaultOffset(settings.pillAtTop)
    }

    private fun defaultOffset(top: Boolean) = if (top) dp(56) else dp(180)

    init {
        setupTouch()
    }

    fun show() {
        if (attached) return
        wm.addView(root, params)
        attached = true
    }

    fun remove() {
        if (!attached) return
        wm.removeView(root)
        attached = false
        screenRect = null
    }

    fun update(new: PillState) {
        val old = state
        state = new
        dotBg.setColor(new.tone.color)
        spinner.visibility = if (new.busy && !new.collapsed) View.VISIBLE else View.GONE
        text.visibility = if (new.collapsed) View.GONE else View.VISIBLE
        root.setPadding(
            dp(if (new.collapsed) 10 else 16), dp(if (new.collapsed) 10 else 11),
            dp(if (new.collapsed) 10 else 16), dp(if (new.collapsed) 10 else 11),
        )
        if (new.text != old.text) crossfade(new.text)
    }

    fun setBusy(busy: Boolean) = update(state.copy(busy = busy))

    private fun crossfade(newText: String) {
        if (text.text.isNullOrEmpty()) {
            text.text = newText
            return
        }
        text.animate().cancel()
        text.animate().alpha(0f).setDuration(120).withEndAction {
            text.text = newText
            text.animate().alpha(1f).setDuration(160).start()
        }.start()
    }

    private fun refreshRect() {
        if (!attached) return
        root.post {
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            val pad = dp(8) // shadow / stroke margin
            screenRect = Rect(loc[0] - pad, loc[1] - pad, loc[0] + root.width + pad, loc[1] + root.height + pad)
        }
    }

    private fun setupTouch() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downY = 0f
        var startY = 0
        var dragging = false
        var longFired = false
        val longPress = Runnable {
            longFired = true
            root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onLongPress()
        }
        root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    startY = params.y
                    dragging = false
                    longFired = false
                    handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (!dragging && abs(dy) > slop) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        val top = params.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP
                        params.y = (startY + if (top) dy else -dy).toInt().coerceAtLeast(0)
                        wm.updateViewLayout(root, params)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    when {
                        dragging -> snapToEdge()
                        !longFired && e.actionMasked == MotionEvent.ACTION_UP -> onTap()
                    }
                }
            }
            true
        }
    }

    /** Re-anchor to whichever edge the pill is now closer to, keeping its position. */
    private fun snapToEdge() {
        val top = params.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP
        val h = root.height
        val centerY = if (top) params.y + h / 2 else screen.height() - params.y - h / 2
        val nowTop = centerY < screen.height() / 2
        if (nowTop != top) {
            params.gravity = (if (nowTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
            params.y = (screen.height() - params.y - h).coerceAtLeast(0)
        }
        wm.updateViewLayout(root, params)
        settings.pillAtTop = nowTop
        settings.pillOffset = params.y
        refreshRect()
    }
}
