package vn.tocdo.app.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import vn.tocdo.app.tr
import vn.tocdo.app.core.AlertLevel
import vn.tocdo.app.core.OverSpeedBlink
import vn.tocdo.app.core.GpsStatus
import vn.tocdo.app.core.SpeedUiState
import kotlin.math.min

/** Draws the same layout as the phone screen onto a plain Canvas (Android Auto surface). */
class SpeedPainter {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DIM
        textAlign = Paint.Align.CENTER
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun draw(canvas: Canvas, full: Rect, area: Rect, state: SpeedUiState, signVisible: Boolean, note: String?, speedDimmed: Boolean = false) {
        canvas.drawColor(Color.BLACK)
        if (area.isEmpty) return
        val statusH = (area.height() * 0.12f).coerceAtLeast(24f)
        val top = area.top.toFloat()
        val bottom = area.bottom - statusH
        val h = bottom - top
        val halfW = area.width() / 2f

        // Speed (left half)
        text.color = when (state.alert) {
            AlertLevel.OVER -> OVER
            AlertLevel.WARN -> WARN
            AlertLevel.NONE -> Color.WHITE
        }
        if (speedDimmed) text.alpha = (255 * OverSpeedBlink.DIM_ALPHA).toInt()
        text.textSize = min(h * 0.6f, halfW * 0.9f / 1.85f)
        val cxL = area.left + halfW / 2
        val cy = top + h / 2
        val label = state.speedKmh?.toString() ?: "--"
        canvas.drawText(label, cxL, cy + text.textSize * 0.36f, text)
        text.alpha = 255
        small.textSize = h * 0.07f
        canvas.drawText("km/h", cxL, cy + text.textSize * 0.36f + small.textSize * 1.4f, small)

        // Limit sign (right half)
        if (signVisible) {
            val r = min(halfW, h) * 0.35f
            val cxR = area.left + halfW * 1.5f
            fill.color = Color.WHITE
            canvas.drawCircle(cxR, cy, r, fill)
            val stroke = r * 0.2f
            ring.strokeWidth = stroke
            ring.color = if (state.limit == null || state.limitInferred) SIGN_GRAY else SIGN_RED
            canvas.drawCircle(cxR, cy, r - stroke / 2, ring)
            val lim = state.limit?.toString() ?: "--"
            text.color = Color.BLACK
            text.textSize = r * 2 * (if (lim.length >= 3) 0.36f else 0.46f)
            canvas.drawText(lim, cxR, cy + text.textSize * 0.36f, text)
        }

        // Status line
        val status = note ?: when {
            state.gps == GpsStatus.NO_PERMISSION -> tr("Mở app trên điện thoại để cấp quyền vị trí", "Open the app on the phone to grant location permission")
            state.gps == GpsStatus.DISABLED -> tr("GPS điện thoại đang tắt", "Phone GPS is off")
            state.gps == GpsStatus.LOST -> tr("Mất tín hiệu GPS", "GPS signal lost")
            !state.dbReady -> state.dbMessage
            state.limit == null -> tr("Chưa khớp đường", "No road matched")
            else -> state.roadName ?: tr("Đường không tên", "Unnamed road")
        }
        small.textSize = statusH * 0.6f
        small.color = Color.WHITE
        canvas.drawText(status.take(60), area.exactCenterX(), area.bottom - statusH * 0.3f, small)
        small.color = DIM
    }

    private companion object {
        val DIM = Color.rgb(0x9A, 0x9A, 0x9A)
        val WARN = Color.rgb(0xFF, 0xD6, 0x0A)
        val OVER = Color.rgb(0xFF, 0x3B, 0x30)
        val SIGN_RED = Color.rgb(0xD7, 0x14, 0x1A)
        val SIGN_GRAY = Color.rgb(0x8E, 0x8E, 0x93)
    }
}
