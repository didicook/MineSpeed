package vn.tocdo.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import android.os.SystemClock
import vn.tocdo.app.core.AlertLevel
import vn.tocdo.app.core.OverSpeedBlink
import vn.tocdo.app.core.GpsStatus
import vn.tocdo.app.core.SpeedRepository
import vn.tocdo.app.core.SpeedUiState
import kotlin.math.hypot
import kotlin.math.max

/**
 * Optional floating bubble (speed + limit sign) drawn over other apps, e.g. on top of Google Maps.
 * Shown while the setting is on, "display over other apps" is granted and MainActivity is not visible.
 * Drag to move (position is remembered), tap to open the app, long-press to hide it until the app is
 * opened again. Owned by SpeedService (main thread).
 */
class SpeedOverlay(private val context: Context, private val prefs: Prefs) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val enabled = MutableStateFlow(prefs.overlay)
    /** Hidden by a long-press; cleared the next time MainActivity is shown. */
    private val dismissed = MutableStateFlow(false)
    private var view: BubbleView? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.KEY_OVERLAY -> enabled.value = prefs.overlay
            Prefs.KEY_OVERLAY_SCALE -> if (view != null) { hide(); show() } // rebuild at the new size
        }
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        },
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        val d = context.resources.displayMetrics.density
        x = prefs.overlayX.takeIf { it >= 0 } ?: (16 * d).toInt()
        y = prefs.overlayY.takeIf { it >= 0 } ?: (96 * d).toInt()
    }

    fun start() {
        prefs.registerListener(prefListener)
        scope.launch {
            combine(enabled, activityVisible, dismissed) { on, uiVisible, hidden -> on && !uiVisible && !hidden }
                .distinctUntilChanged()
                .collect { want -> if (want && canDraw(context)) show() else hide() }
        }
        scope.launch { SpeedRepository.state.collect { view?.update(it) } }
        scope.launch { activityVisible.collect { if (it) dismissed.value = false } }
    }

    fun stop() {
        prefs.unregisterListener(prefListener)
        scope.cancel()
        hide()
    }

    private fun show() {
        if (view != null) return
        val v = BubbleView(context, prefs.overlayScale)
        v.update(SpeedRepository.state.value)
        attachTouch(v)
        try {
            wm.addView(v, params)
            view = v
        } catch (_: Exception) {
            // Permission revoked between the check and addView.
        }
    }

    private fun hide() {
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouch(v: View) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        // Only buzz here; hide on ACTION_UP so the rest of the gesture is not delivered to the app below.
        val longPress = Runnable {
            longPressed = true
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                    longPressed = false
                    v.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && !longPressed && hypot(dx, dy) > slop) {
                        dragging = true
                        v.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        val dm = context.resources.displayMetrics
                        params.x = (startX + dx.toInt()).coerceIn(0, max(0, dm.widthPixels - v.width))
                        params.y = (startY + dy.toInt()).coerceIn(0, max(0, dm.heightPixels - v.height))
                        runCatching { wm.updateViewLayout(v, params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPress)
                    when {
                        longPressed -> {
                            dismissed.value = true
                            Toast.makeText(context, tr("Đã ẩn bong bóng — mở app Minespeed để hiện lại", "Bubble hidden — open Minespeed to show it again"), Toast.LENGTH_SHORT)
                                .show()
                        }
                        dragging -> {
                            prefs.overlayX = params.x
                            prefs.overlayY = params.y
                        }
                        else -> openApp()
                    }
                }
                MotionEvent.ACTION_CANCEL -> v.removeCallbacks(longPress)
            }
            true
        }
    }

    private fun openApp() {
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        }
    }

    companion object {
        /** Set by MainActivity in onStart/onStop so the bubble does not duplicate the full screen. */
        val activityVisible = MutableStateFlow(false)

        fun canDraw(context: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)
    }
}

/** Rounded dark pill: speed (coloured by alert level) on the left, round limit sign on the right. */
private class BubbleView(context: Context, scale: Float) : View(context) {
    /** One layout unit: dp x scale. The base (1x) design is a 156 x 64 dp pill. */
    private val d = resources.displayMetrics.density * scale
    private val h = 64 * d
    private val w = 156 * d
    private var state = SpeedUiState()

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0xD9, 0, 0, 0) }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DIM
        textAlign = Paint.Align.CENTER
        textSize = 10 * d
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    fun update(s: SpeedUiState) {
        val changed = s.speedKmh != state.speedKmh || s.limit != state.limit || s.alert != state.alert ||
            s.limitInferred != state.limitInferred || s.gps != state.gps
        state = s
        if (changed) invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(w.toInt(), h.toInt())

    override fun onDraw(canvas: Canvas) {
        val inset = border.strokeWidth / 2
        rect.set(inset, inset, width - inset, height - inset)
        val radius = rect.height() / 2
        canvas.drawRoundRect(rect, radius, radius, bg)
        border.color = when (state.alert) {
            AlertLevel.OVER -> OVER
            AlertLevel.WARN -> WARN
            AlertLevel.NONE -> Color.argb(0x66, 0xFF, 0xFF, 0xFF)
        }
        canvas.drawRoundRect(rect, radius, radius, border)

        // Speed
        val cy = height / 2f
        val speedCx = (width - height) / 2f + 6 * d
        text.color = when (state.alert) {
            AlertLevel.OVER -> OVER
            AlertLevel.WARN -> WARN
            AlertLevel.NONE -> Color.WHITE
        }
        text.textSize = 32 * d
        val label = if (state.gps == GpsStatus.OK) state.speedKmh?.toString() ?: "--" else "--"
        if (OverSpeedBlink.blinks(state.alert)) {
            val now = SystemClock.uptimeMillis()
            if (OverSpeedBlink.dimmed(now)) text.alpha = (255 * OverSpeedBlink.DIM_ALPHA).toInt()
            postInvalidateDelayed(OverSpeedBlink.PERIOD_MS - now % OverSpeedBlink.PERIOD_MS)
        }
        canvas.drawText(label, speedCx, cy + 6 * d, text)
        text.alpha = 255
        canvas.drawText("km/h", speedCx, cy + 21 * d, small)

        // Limit sign
        val r = height * 0.45f
        val cx = width - height / 2f
        canvas.drawCircle(cx, cy, r, fill)
        ring.strokeWidth = r * 0.2f
        ring.color = if (state.limit == null || state.limitInferred) SIGN_GRAY else SIGN_RED
        canvas.drawCircle(cx, cy, r - ring.strokeWidth / 2, ring)
        val lim = state.limit?.toString() ?: "--"
        text.color = Color.BLACK
        text.textSize = r * 2 * (if (lim.length >= 3) 0.36f else 0.46f)
        canvas.drawText(lim, cx, cy + text.textSize * 0.36f, text)
    }

    private companion object {
        val DIM = Color.rgb(0x9A, 0x9A, 0x9A)
        val WARN = Color.rgb(0xFF, 0xD6, 0x0A)
        val OVER = Color.rgb(0xFF, 0x3B, 0x30)
        val SIGN_RED = Color.rgb(0xD7, 0x14, 0x1A)
        val SIGN_GRAY = Color.rgb(0x8E, 0x8E, 0x93)
    }
}
