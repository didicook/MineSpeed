package vn.tocdo.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class GpsStatus { NO_PERMISSION, DISABLED, SEARCHING, OK, LOST }

data class SpeedUiState(
    val serviceRunning: Boolean = false,
    val gps: GpsStatus = GpsStatus.SEARCHING,
    /** null = "--" (no fix / GPS lost). */
    val speedKmh: Int? = null,
    val accuracyM: Int? = null,
    val satsUsed: Int = 0,
    val satsTotal: Int = 0,
    /** null = no road matched ("--"). */
    val limit: Int? = null,
    val limitInferred: Boolean = false,
    val roadName: String? = null,
    val highway: String? = null,
    val alert: AlertLevel = AlertLevel.NONE,
    /** SystemClock.elapsedRealtime() of the last limit change; the sign flashes for 2 s after it. */
    val limitChangedAt: Long = 0L,
    val dbReady: Boolean = false,
    val dbMessage: String = vn.tocdo.app.tr("Đang mở dữ liệu…", "Opening data…"),
    val dataDate: String? = null,
)

/** Single source of truth shared by the phone UI (Compose) and the Android Auto surface. */
object SpeedRepository {
    private val _state = MutableStateFlow(SpeedUiState())
    val state: StateFlow<SpeedUiState> = _state

    fun update(f: (SpeedUiState) -> SpeedUiState) = _state.update(f)
}
