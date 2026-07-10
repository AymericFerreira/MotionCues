package io.github.aymericferreira.motioncues.overlay

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.LifecycleService
import io.github.aymericferreira.motioncues.MainActivity
import io.github.aymericferreira.motioncues.R
import io.github.aymericferreira.motioncues.motion.MotionEngine
import io.github.aymericferreira.motioncues.motion.VehicleDetector
import io.github.aymericferreira.motioncues.settings.PatternStyle
import io.github.aymericferreira.motioncues.settings.Settings
import io.github.aymericferreira.motioncues.settings.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Foreground service that owns the WindowManager overlay and the motion sensors.
 *
 * It runs in one of two states once armed:
 *  - **active**: the overlay window is added and the dots animate.
 *  - **monitoring** (auto-detect on): no window; the [VehicleDetector] adds/removes the window
 *    in-process as a vehicle starts/stops moving. Doing this in-process avoids the Android 12+
 *    background foreground-service-start restriction — the service is only ever *started* from the
 *    foreground (app button or Quick Settings tile).
 *
 * Sensor registration is state-dependent to keep long car rides cheap: full-rate motion sensors
 * only while the overlay is visible, a slow accelerometer while merely monitoring, and nothing at
 * all while the screen is off (nobody is reading a dark screen).
 */
class OverlayService : LifecycleService(), SensorEventListener {

    private lateinit var windowManager: WindowManager
    private lateinit var sensorManager: SensorManager
    private lateinit var store: SettingsStore

    private val engine = MotionEngine()
    private val detector = VehicleDetector()
    private var overlayView: OverlayView? = null

    private var settings: Settings = Settings()
    private var settingsLoaded = false
    private var armed = false
    private var overlayShown = false
    private var screenOn = true

    private val sensorTiming = SensorSampleTiming(MAX_DRIFT_DT, MAX_DETECTOR_DT)
    private var hasLinearSensor = false
    private var hasGravitySensor = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    updateOverlayAnimation()
                    updateSensorRegistration()
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    engine.reset() // stale filter state after the gap
                    updateScreenRotation()
                    updateSensorRegistration()
                    updateOverlayAnimation()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        store = SettingsStore(applicationContext)
        createNotificationChannel()

        hasLinearSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) != null
        hasGravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY) != null
        screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive

        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })

        lifecycleScope.launch {
            store.settings.collect { newSettings ->
                val firstLoad = !settingsLoaded
                val autoChanged = !firstLoad && newSettings.autoDetect != settings.autoDetect
                val patternChanged = !firstLoad && newSettings.patternStyle != settings.patternStyle
                settings = newSettings
                settingsLoaded = true
                overlayView?.applySettings(newSettings)
                if (armed) {
                    if (autoChanged) detector.reset()
                    if (firstLoad || autoChanged) applyArmedVisibility()
                    if (firstLoad || autoChanged || patternChanged) {
                        updateOverlayAnimation()
                        updateSensorRegistration()
                    }
                    if (firstLoad || autoChanged) updateNotification()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopArmed()
                return START_NOT_STICKY
            }
        }
        // ACTION_START (or restart): go foreground promptly to satisfy the FGS time limit.
        startForegroundCompat()
        _running.value = true
        armed = true
        engine.reset()
        detector.reset()
        updateScreenRotation()
        // The show/hide decision needs the persisted settings; if the DataStore read hasn't
        // delivered them yet, the collector above applies it on first load instead.
        if (settingsLoaded) applyArmedVisibility()
        updateSensorRegistration()
        updateNotification()
        return START_STICKY
    }

    /** Manual mode shows the overlay; auto-detect shows it only while the detector says vehicle. */
    private fun applyArmedVisibility() {
        if (!settings.autoDetect || detector.inVehicle) showOverlay() else hideOverlay()
    }

    // ---- Sensors ----

    /**
     * (Re)register exactly the sensors the current state needs:
     *  - overlay visible: drift source at game rate (linear-acceleration, or raw accelerometer as
     *    fallback) plus a gravity reference for the orientation axes;
     *  - monitoring only: raw accelerometer at the slow UI rate for the vehicle detector;
     *  - screen off or not armed: nothing.
     */
    private fun updateSensorRegistration() {
        sensorManager.unregisterListener(this)
        sensorTiming.reset()
        if (!armed || !screenOn) return

        val needDrift = overlayShown && settings.patternStyle != PatternStyle.STATIC
        val needDetector = settings.autoDetect

        if (needDrift && hasLinearSensor) {
            sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        if (needDrift && hasGravitySensor) {
            sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }

        // Raw accelerometer: drift fallback (game rate), gravity estimation when there is no
        // gravity sensor (UI rate), and/or the vehicle detector (slow rate). Register once at the
        // fastest rate anything needs.
        val accelRate = when {
            needDrift && !hasLinearSensor -> SensorManager.SENSOR_DELAY_GAME
            needDrift && !hasGravitySensor -> SensorManager.SENSOR_DELAY_UI
            needDetector -> SensorManager.SENSOR_DELAY_NORMAL
            else -> -1
        }
        if (accelRate >= 0) {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensorManager.registerListener(this, it, accelRate)
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> handleLinearAcceleration(event)
            Sensor.TYPE_GRAVITY -> {
                engine.setGravity(event.values[0], event.values[1], event.values[2])
            }
            Sensor.TYPE_ACCELEROMETER -> handleAccelerometer(event)
        }
    }

    private fun handleLinearAcceleration(event: SensorEvent) {
        if (!needsMotionCues) return
        val dt = sensorTiming.linear(event.timestamp)
        if (dt <= 0f) return
        val drift = engine.update(
            event.values[0], event.values[1], event.values[2],
            settings.sensitivity, dt,
        )
        overlayView?.setDrift(drift)
    }

    private fun handleAccelerometer(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        if (needsMotionCues && (!hasLinearSensor || !hasGravitySensor)) {
            updateDriftFromAccelerometer(x, y, z, sensorTiming.accelerometer(event.timestamp))
        }
        if (settings.autoDetect) {
            updateVehicleDetection(x, y, z, sensorTiming.detector(event.timestamp))
        }
    }

    private fun updateDriftFromAccelerometer(x: Float, y: Float, z: Float, dt: Float) {
        if (dt <= 0f) return
        if (!hasLinearSensor) {
            overlayView?.setDrift(
                engine.updateFromAccelerometer(x, y, z, settings.sensitivity, dt)
            )
        } else {
            engine.updateGravityEstimate(x, y, z, dt)
        }
    }

    private fun updateVehicleDetection(x: Float, y: Float, z: Float, dt: Float) {
        if (dt <= 0f) return
        val inVehicle = detector.addSample(sqrt(x * x + y * y + z * z), dt)
        if (inVehicle != overlayShown) {
            applyArmedVisibility()
            updateNotification()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---- Overlay window ----

    private fun showOverlay() {
        if (overlayShown) return
        // The user can revoke the overlay permission from system settings while we are armed;
        // adding the window would then throw. Shut down cleanly instead of crashing.
        if (!android.provider.Settings.canDrawOverlays(this)) {
            stopArmed()
            return
        }
        val view = overlayView ?: OverlayView(this).also {
            it.applySettings(settings)
            overlayView = it
        }
        val added = runCatching { windowManager.addView(view, overlayLayoutParams()) }.isSuccess
        if (!added) {
            stopArmed()
            return
        }
        overlayShown = true
        updateOverlayAnimation()
        updateSensorRegistration()
    }

    private fun hideOverlay() {
        if (!overlayShown) return
        overlayView?.let {
            it.stop()
            runCatching { windowManager.removeView(it) }
        }
        overlayShown = false
        updateSensorRegistration()
    }

    private val needsMotionCues: Boolean
        get() = overlayShown && settings.patternStyle != PatternStyle.STATIC

    private fun updateOverlayAnimation() {
        val view = overlayView ?: return
        if (screenOn && needsMotionCues) view.start() else view.stop()
    }

    private fun overlayLayoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Extend the dot ring into the display cutout area instead of leaving a bare notch strip.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    // ---- Rotation ----

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenRotation()
    }

    private fun updateScreenRotation() {
        // Surface.ROTATION_0..270 are defined as 0..3 quarter-turns, matching the engine's input.
        @Suppress("DEPRECATION")
        engine.setScreenRotation(windowManager.defaultDisplay.rotation)
        // Rotation can clear the engine's projected filter state; keep the renderer in sync instead
        // of letting it continue with a drift vector expressed in the previous screen basis.
        overlayView?.setDrift(engine.currentDrift)
    }

    // ---- Lifecycle / foreground ----

    private fun stopArmed() {
        armed = false
        _running.value = false
        hideOverlay()
        sensorManager.unregisterListener(this)
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        armed = false
        _running.value = false
        hideOverlay()
        sensorManager.unregisterListener(this)
        runCatching { unregisterReceiver(screenReceiver) }
        overlayView = null
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        // The "specialUse" FGS type (and its permission) only exist from Android 14 (API 34).
        // On older versions, declaring a type isn't required, so use the 2-arg form.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
    }

    private fun updateNotification() {
        if (!_running.value) return
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_motion_cues)
        .setContentTitle(getString(R.string.notif_title))
        .setContentText(
            getString(
                if (overlayShown) R.string.notif_text_active else R.string.notif_text_monitoring
            )
        )
        .setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        )
        .addAction(
            R.drawable.ic_motion_cues,
            getString(R.string.notif_stop),
            PendingIntent.getService(
                this, 1,
                Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = getString(R.string.notif_channel_desc) }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "motion_cues_overlay"
        private const val NOTIFICATION_ID = 1
        const val ACTION_START = "io.github.aymericferreira.motioncues.START"
        const val ACTION_STOP = "io.github.aymericferreira.motioncues.STOP"

        /** Drift dt clamp: one missed frame's worth. */
        private const val MAX_DRIFT_DT = 0.1f

        /** Detector dt clamp: generous, so slow sensor delivery still advances dwell timers. */
        private const val MAX_DETECTOR_DT = 0.5f

        private val _running = MutableStateFlow(false)

        /** Observable running state for the UI and the Quick Settings tile. */
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, OverlayService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, OverlayService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}
