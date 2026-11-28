package vn.tocdo.app.car

import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import vn.tocdo.app.Prefs
import vn.tocdo.app.SpeedService
import vn.tocdo.app.tr
import vn.tocdo.app.core.OverSpeedBlink
import vn.tocdo.app.core.SpeedRepository
import vn.tocdo.app.core.SpeedUiState

/**
 * Android Auto entry point (category NAVIGATION, so the app may draw on the car display surface).
 * Shares SpeedService / RoadMatcher / SQLite with the phone UI through SpeedRepository.
 */
class SpeedCarAppService : CarAppService() {
    // Personal sideloaded app: accept any host (Android Auto, Desktop Head Unit).
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = SpeedSession()
}

class SpeedSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        val note = try {
            SpeedService.start(carContext)
            null
        } catch (e: Exception) {
            tr("Mở app Minespeed trên điện thoại một lần để bắt đầu", "Open Minespeed on the phone once to start")
        }
        return SpeedCarScreen(carContext, note)
    }
}

class SpeedCarScreen(carContext: CarContext, private var note: String?) : Screen(carContext) {
    private val painter = SpeedPainter()
    private val prefs = Prefs(carContext)
    private val main = Handler(Looper.getMainLooper())
    private var surface: Surface? = null
    private var full = Rect()
    private var stable = Rect()
    private var state: SpeedUiState = SpeedRepository.state.value
    private var collectJob: Job? = null

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(container: SurfaceContainer) {
            surface = container.surface
            full = Rect(0, 0, container.width, container.height)
            if (stable.isEmpty) stable = Rect(full)
            render()
        }

        override fun onSurfaceDestroyed(container: SurfaceContainer) {
            surface = null
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            if (stable.isEmpty) stable = Rect(visibleArea)
            render()
        }

        override fun onStableAreaChanged(stableArea: Rect) {
            stable = Rect(stableArea)
            render()
        }
    }

    /** Re-render 4x per second while the sign is flashing after a limit change. */
    private val flashTick = object : Runnable {
        override fun run() {
            render()
            if (SystemClock.elapsedRealtime() - state.limitChangedAt < 2000) main.postDelayed(this, 250)
        }
    }

    /** Re-render on each blink edge while over the limit. */
    private val blinkTick = object : Runnable {
        override fun run() {
            render()
            if (OverSpeedBlink.blinks(state.alert)) {
                main.postDelayed(this, OverSpeedBlink.PERIOD_MS - SystemClock.uptimeMillis() % OverSpeedBlink.PERIOD_MS)
            }
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
                collectJob = lifecycleScope.launch {
                    SpeedRepository.state.collect { s ->
                        val changed = s.limitChangedAt != state.limitChangedAt
                        val startBlink = OverSpeedBlink.blinks(s.alert) && !OverSpeedBlink.blinks(state.alert)
                        state = s
                        if (startBlink) { main.removeCallbacks(blinkTick); main.post(blinkTick) }
                        if (s.serviceRunning) note = null
                        if (changed) {
                            main.removeCallbacks(flashTick); main.post(flashTick)
                        } else {
                            render()
                        }
                    }
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                collectJob?.cancel()
                main.removeCallbacksAndMessages(null)
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
            }
        })
    }

    private fun render() {
        val s = surface ?: return
        if (!s.isValid) return
        val since = SystemClock.elapsedRealtime() - state.limitChangedAt
        val signVisible = state.limitChangedAt == 0L || since >= 2000 || (since / 250) % 2 == 1L
        try {
            val canvas = s.lockCanvas(null)
            try {
                painter.draw(
                    canvas, full, stable, state, signVisible, note,
                    speedDimmed = OverSpeedBlink.blinks(state.alert) && OverSpeedBlink.dimmed(SystemClock.uptimeMillis()),
                )
            } finally {
                s.unlockCanvasAndPost(canvas)
            }
        } catch (_: Exception) {
        }
    }

    override fun onGetTemplate(): Template {
        val soundAction = Action.Builder()
            .setTitle(if (prefs.soundOn) tr("Âm: Bật", "Sound: On") else tr("Âm: Tắt", "Sound: Off"))
            .setOnClickListener {
                prefs.soundOn = !prefs.soundOn
                invalidate()
            }
            .build()
        return NavigationTemplate.Builder()
            .setActionStrip(ActionStrip.Builder().addAction(soundAction).build())
            .build()
    }
}
