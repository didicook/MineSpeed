package vn.tocdo.app.core

/**
 * GPS speed filtering (plan section "GPS & speed"):
 * reject fixes with accuracy > 30 m or older than 3 s, speed from Location.speed or
 * distance/time, exponential smoothing alpha = 0.5, show 0 below 3 km/h.
 */
class SpeedTracker(private val alpha: Double = 0.5) {
    private var smoothed: Double? = null
    private var prevLat = 0.0
    private var prevLon = 0.0
    private var prevTimeMs = -1L

    fun reset() {
        smoothed = null
        prevTimeMs = -1
    }

    /**
     * @param speedMps Location.speed if hasSpeed(), else null.
     * @return smoothed speed in km/h (not yet clamped for display).
     */
    fun onFix(lat: Double, lon: Double, timeMs: Long, speedMps: Float?): Double {
        val raw = when {
            speedMps != null -> speedMps * 3.6
            prevTimeMs >= 0 && timeMs > prevTimeMs ->
                Geo.distanceM(prevLat, prevLon, lat, lon) / ((timeMs - prevTimeMs) / 1000.0) * 3.6
            else -> 0.0
        }
        prevLat = lat; prevLon = lon; prevTimeMs = timeMs
        val s = smoothed?.let { alpha * raw + (1 - alpha) * it } ?: raw
        smoothed = s
        return s
    }

    companion object {
        const val MAX_ACCURACY_M = 30f
        const val MAX_AGE_MS = 3_000L
        const val LOST_AFTER_MS = 5_000L

        fun accept(accuracyM: Float?, ageMs: Long): Boolean =
            (accuracyM == null || accuracyM <= MAX_ACCURACY_M) && ageMs <= MAX_AGE_MS

        fun displayKmh(smoothedKmh: Double): Int = if (smoothedKmh < 3.0) 0 else Math.round(smoothedKmh).toInt()
    }
}

enum class AlertLevel { NONE, WARN, OVER }

/** Over-speed colour/beep rules and "limit changed" detection (plan section "UI"). */
class AlertPolicy {
    private var lastBeepAt = Long.MIN_VALUE / 2
    private var wasOver = false
    private var lastLimit: Int? = null

    fun level(speedKmh: Int?, limit: Int?, toleranceKmh: Int): AlertLevel {
        if (speedKmh == null || limit == null) return AlertLevel.NONE
        val over = speedKmh - limit
        return when {
            over > toleranceKmh -> AlertLevel.OVER
            over >= 1 -> AlertLevel.WARN
            else -> AlertLevel.NONE
        }
    }

    /** Beep once when entering OVER, then every [repeatMs] while still over. */
    fun shouldBeep(level: AlertLevel, nowMs: Long, repeatMs: Long): Boolean {
        val over = level == AlertLevel.OVER
        val beep = over && (!wasOver || nowMs - lastBeepAt >= repeatMs)
        if (beep) lastBeepAt = nowMs
        wasOver = over
        return beep
    }

    /** True when a known limit changes to a different known limit (gaps with no road are ignored). */
    fun limitChanged(limit: Int?): Boolean {
        if (limit == null) return false
        val changed = lastLimit != null && lastLimit != limit
        lastLimit = limit
        return changed
    }
}

/** While at least 1 km/h over the limit (WARN or OVER), the speed number blinks between full and [DIM_ALPHA] every [PERIOD_MS] (phone, car, bubble). */
object OverSpeedBlink {
    const val PERIOD_MS = 400L
    const val DIM_ALPHA = 0.15f

    fun blinks(level: AlertLevel): Boolean = level != AlertLevel.NONE

    /** True during the dimmed half of the blink cycle. */
    fun dimmed(nowMs: Long): Boolean = (nowMs / PERIOD_MS) % 2 == 1L
}
