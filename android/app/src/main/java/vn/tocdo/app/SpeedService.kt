package vn.tocdo.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import vn.tocdo.app.core.AlertLevel
import vn.tocdo.app.core.AlertPolicy
import vn.tocdo.app.core.GpsStatus
import vn.tocdo.app.core.RoadMatcher
import vn.tocdo.app.core.SpeedRepository
import vn.tocdo.app.core.SpeedTracker

/**
 * Foreground service (type location): GPS 1 Hz -> filter/smooth -> RoadMatcher -> SpeedRepository.
 * All GPS + SQLite work runs on one background HandlerThread.
 */
class SpeedService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var lm: LocationManager
    private lateinit var prefs: Prefs
    private lateinit var beeper: Beeper
    private lateinit var logger: TripLogger
    private lateinit var overlay: SpeedOverlay

    private var db: SpeedDb? = null
    private var matcher: RoadMatcher? = null
    private val tracker = SpeedTracker()
    private val alerts = AlertPolicy()
    private var lastFixElapsed = 0L
    private var gnssCallback: Any? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        prefs = Prefs(this)
        beeper = Beeper(this)
        logger = TripLogger(this)
        overlay = SpeedOverlay(this, prefs).also { it.start() }
        thread = HandlerThread("speed").also { it.start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RELOAD_DB -> handler.post { openDb() }
        }
        if (!hasLocationPermission()) {
            SpeedRepository.update { it.copy(gps = GpsStatus.NO_PERMISSION, serviceRunning = false) }
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            try {
                ServiceCompat.startForeground(
                    this, NOTIFICATION_ID, buildNotification(),
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
                )
            } catch (e: Exception) {
                // e.g. started from background without "while in use" location access.
                SpeedRepository.update { it.copy(serviceRunning = false, dbMessage = tr("Không chạy nền được: ${e.message}", "Cannot run in background: ${e.message}")) }
                stopSelf()
                return START_NOT_STICKY
            }
            started = true
            SpeedRepository.update { it.copy(serviceRunning = true) }
            handler.post {
                openDb()
                startGps()
                handler.postDelayed(watchdog, 1000)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        overlay.stop()
        handler.removeCallbacksAndMessages(null)
        handler.post {
            stopGps()
            db?.close()
            db = null
            logger.close()
        }
        thread.quitSafely()
        beeper.release()
        SpeedRepository.update {
            it.copy(serviceRunning = false, speedKmh = null, limit = null, alert = AlertLevel.NONE)
        }
        super.onDestroy()
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- data

    private fun openDb() {
        db?.close()
        db = null
        matcher = null
        val installError = SpeedDb.installBundled(this, prefs) { msg ->
            SpeedRepository.update { it.copy(dbReady = false, dbMessage = msg) }
        }
        when (val r = SpeedDb.open(this)) {
            is SpeedDb.Companion.OpenResult.Ok -> {
                db = r.db
                matcher = RoadMatcher(r.db)
                SpeedRepository.update { it.copy(dbReady = true, dbMessage = "", dataDate = r.db.dataDate) }
            }
            is SpeedDb.Companion.OpenResult.Error -> SpeedRepository.update {
                it.copy(dbReady = false, dbMessage = installError ?: r.message, dataDate = null, limit = null)
            }
        }
    }

    // ---------------------------------------------------------------- GPS

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderEnabled(provider: String) {
            SpeedRepository.update { it.copy(gps = GpsStatus.SEARCHING) }
        }
        override fun onProviderDisabled(provider: String) {
            SpeedRepository.update { it.copy(gps = GpsStatus.DISABLED, speedKmh = null, alert = AlertLevel.NONE) }
        }
        @Deprecated("Required on API < 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            SpeedRepository.update { it.copy(gps = GpsStatus.DISABLED) }
        } else {
            SpeedRepository.update { it.copy(gps = GpsStatus.SEARCHING) }
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, thread.looper)
        } catch (e: Exception) {
            SpeedRepository.update { it.copy(gps = GpsStatus.DISABLED, dbMessage = tr("GPS lỗi: ${e.message}", "GPS error: ${e.message}")) }
        }
        val cb = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                var used = 0
                for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
                SpeedRepository.update { it.copy(satsUsed = used, satsTotal = status.satelliteCount) }
            }
        }
        try {
            @Suppress("DEPRECATION")
            lm.registerGnssStatusCallback(cb, handler)
            gnssCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun stopGps() {
        lm.removeUpdates(listener)
        (gnssCallback as? GnssStatus.Callback)?.let { lm.unregisterGnssStatusCallback(it) }
        gnssCallback = null
    }

    private fun onFix(loc: Location) {
        val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000
        val accuracy = if (loc.hasAccuracy()) loc.accuracy else null
        if (!SpeedTracker.accept(accuracy, ageMs)) return
        lastFixElapsed = SystemClock.elapsedRealtime()

        val smoothed = tracker.onFix(loc.latitude, loc.longitude, loc.time, if (loc.hasSpeed()) loc.speed else null)
        val speed = SpeedTracker.displayKmh(smoothed)
        val bearing = if (loc.hasBearing()) loc.bearing.toDouble() else null

        val m = try {
            matcher?.match(loc.latitude, loc.longitude, smoothed, bearing)
        } catch (e: Exception) {
            null
        }
        val limit = m?.limit
        val level = alerts.level(speed, limit, prefs.toleranceKmh)
        val now = SystemClock.elapsedRealtime()
        val changed = alerts.limitChanged(limit)
        if (prefs.soundOn) {
            if (alerts.shouldBeep(level, now, prefs.beepRepeatSec * 1000L)) beeper.overSpeed()
            else if (changed) beeper.ting()
        } else {
            alerts.shouldBeep(level, now, prefs.beepRepeatSec * 1000L)
        }

        SpeedRepository.update {
            it.copy(
                gps = GpsStatus.OK,
                speedKmh = speed,
                accuracyM = accuracy?.toInt(),
                limit = limit,
                limitInferred = m?.inferred ?: false,
                roadName = m?.road?.name,
                highway = m?.road?.highway,
                alert = level,
                limitChangedAt = if (changed) now else it.limitChangedAt,
            )
        }

        if (prefs.tripLog) {
            logger.log(
                loc.time, loc.latitude, loc.longitude, accuracy, smoothed, bearing,
                m?.road?.id, m?.road?.highway, limit, m?.inferred ?: false, m?.road?.name,
            )
        } else {
            logger.close()
        }
    }

    /** No accepted fix for 5 s (tunnel, garage) -> show "--". */
    private val watchdog = object : Runnable {
        override fun run() {
            val s = SpeedRepository.state.value
            if (s.gps == GpsStatus.OK && SystemClock.elapsedRealtime() - lastFixElapsed > SpeedTracker.LOST_AFTER_MS) {
                tracker.reset()
                SpeedRepository.update { it.copy(gps = GpsStatus.LOST, speedKmh = null, alert = AlertLevel.NONE) }
            }
            handler.postDelayed(this, 1000)
        }
    }

    // ---------------------------------------------------------------- notification

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, tr("Theo dõi tốc độ", "Speed monitoring"), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SpeedService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_speed)
            .setContentTitle(tr("Minespeed đang chạy", "Minespeed is running"))
            .setContentText(tr("Theo dõi tốc độ và giới hạn tốc độ", "Monitoring speed and speed limit"))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, tr("Dừng", "Stop"), stop)
            .build()
    }

    companion object {
        const val ACTION_STOP = "vn.tocdo.app.STOP"
        const val ACTION_RELOAD_DB = "vn.tocdo.app.RELOAD_DB"
        private const val CHANNEL = "speed"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context, action: String? = null) {
            val i = Intent(context, SpeedService::class.java).setAction(action)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SpeedService::class.java).setAction(ACTION_STOP))
        }
    }
}
