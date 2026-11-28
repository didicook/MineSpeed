package vn.tocdo.app

import android.content.Context

/** User settings (thresholds are adjustable as the plan requires). */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Over the limit by more than this many km/h -> red + beep. 1..tolerance -> yellow. */
    var toleranceKmh: Int
        get() = sp.getInt("tolerance", 5)
        set(v) = sp.edit().putInt("tolerance", v).apply()

    var beepRepeatSec: Int
        get() = sp.getInt("beep_repeat", 10)
        set(v) = sp.edit().putInt("beep_repeat", v).apply()

    var soundOn: Boolean
        get() = sp.getBoolean("sound", true)
        set(v) = sp.edit().putBoolean("sound", v).apply()

    /** Write a CSV of every fix (position, matched way, limit) for checking against real signs. */
    var tripLog: Boolean
        get() = sp.getBoolean("trip_log", false)
        set(v) = sp.edit().putBoolean("trip_log", v).apply()

    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", true)
        set(v) = sp.edit().putBoolean("auto_start", v).apply()

    /** Floating speed bubble over other apps (needs "display over other apps"). */
    var overlay: Boolean
        get() = sp.getBoolean(KEY_OVERLAY, false)
        set(v) = sp.edit().putBoolean(KEY_OVERLAY, v).apply()

    /** Bubble size multiplier: one of OVERLAY_SCALES. */
    var overlayScale: Float
        get() = sp.getFloat(KEY_OVERLAY_SCALE, 2.5f)
        set(v) = sp.edit().putFloat(KEY_OVERLAY_SCALE, v).apply()

    /** UI language; Vietnamese by default. */
    var language: Lang
        get() = if (sp.getString("language", Lang.VI.code) == Lang.EN.code) Lang.EN else Lang.VI
        set(v) = sp.edit().putString("language", v.code).apply()

    /** PackageInfo.lastUpdateTime of the APK whose bundled database was last extracted. */
    var bundledDbStamp: Long
        get() = sp.getLong("bundled_db_stamp", 0L)
        set(v) = sp.edit().putLong("bundled_db_stamp", v).apply()

    /** Bubble position in px; -1 = default. */
    var overlayX: Int
        get() = sp.getInt("overlay_x", -1)
        set(v) = sp.edit().putInt("overlay_x", v).apply()

    var overlayY: Int
        get() = sp.getInt("overlay_y", -1)
        set(v) = sp.edit().putInt("overlay_y", v).apply()

    fun registerListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.registerOnSharedPreferenceChangeListener(l)

    fun unregisterListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.unregisterOnSharedPreferenceChangeListener(l)

    companion object {
        const val KEY_OVERLAY = "overlay"
        const val KEY_OVERLAY_SCALE = "overlay_scale"
        val OVERLAY_SCALES = listOf(1f, 1.5f, 2f, 2.5f)
    }
}
