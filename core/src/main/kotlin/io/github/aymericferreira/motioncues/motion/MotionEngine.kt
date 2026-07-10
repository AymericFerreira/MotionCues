package io.github.aymericferreira.motioncues.motion

import io.github.aymericferreira.motioncues.model.Vec2
import io.github.aymericferreira.motioncues.model.Vec3

/**
 * Turns vehicle acceleration into a screen-space drift vector for the dot field. Pure Kotlin so it
 * can be unit-tested with synthetic sensor sequences (no Android `SensorManager`).
 *
 * Output drift is in **screen fractions per second** (resolution-independent); the renderer
 * multiplies by the screen's reference size.
 *
 * ## Sign convention (pinned by tests)
 * Inputs are vehicle proper-acceleration: `longitudinal` positive = accelerating forward,
 * `lateral` positive = pushed to the right. Dots flow *opposite* to motion so peripheral vision
 * sees "scenery" moving the way the inner ear feels it:
 *  - accelerate forward  -> dots drift **down**  (drift.y > 0, screen +y is down)
 *  - brake               -> dots drift **up**
 *  - accelerate rightward -> dots drift **left**  (drift.x < 0)
 *
 * ## Orientation handling
 * The gravity direction (from the gravity sensor, or low-passed from the raw accelerometer in the
 * fallback path) defines the horizontal plane. The travel ("forward") axis is the horizontal
 * projection of *screen-top + screen-back*: for an upright phone that resolves to the screen
 * normal (-Z), for a phone flat on a lap it resolves to screen-top, and it blends continuously at
 * reading angles in between — so the cue strength no longer depends on how the phone is tilted.
 * The lateral axis is `forward × up`. Yaw (compass heading) is irrelevant: both axes are defined
 * relative to the screen, which is what the rider's eyes and inner ear share.
 *
 * An adaptive bias (a slow-moving mean that is subtracted) still cancels residual sensor offset so
 * steady cruising decays the drift back to zero.
 */
class MotionEngine(private val config: Config = Config()) {

    data class Config(
        /** Smoothing time constant for the acceleration signal, seconds. */
        val accelTau: Float = 0.20f,
        /**
         * Time constant for the adaptive bias, seconds. With gravity-based orientation handling
         * the bias only needs to cancel slow sensor offset, so it can be long enough that a
         * sustained highway curve or braking event keeps its cue.
         */
        val biasTau: Float = 8.0f,
        /** Gravity low-pass time constant for the accelerometer fallback, seconds. */
        val gravityTau: Float = 2.5f,
        /** Drift gain (screen-fraction/s per m/s²) at sensitivity 0. */
        val minGain: Float = 0.020f,
        /** Drift gain at sensitivity 1. */
        val maxGain: Float = 0.120f,
        /** Below this horizontal-projection magnitude the forward axis is ambiguous; hold the last one. */
        val axisEpsilon: Float = 0.2f,
    )

    // Smoothed lateral/longitudinal acceleration (m/s²).
    private var smoothLat = 0f
    private var smoothLong = 0f

    // Adaptive bias removed from the raw axes.
    private var biasLat = 0f
    private var biasLong = 0f

    // Gravity direction in the device frame. Defaults to the upright-portrait assumption until a
    // gravity sample arrives (external sensor or the accelerometer fallback's low-pass).
    private var gravity = UPRIGHT_GRAVITY
    private var externalGravity = false
    private var gravitySeeded = false
    private var gravityEstimate = Vec3.ZERO

    // Screen-top direction in the device frame, updated on display rotation.
    private var screenTop = Vec3(0f, 1f, 0f)
    private var screenRotation = 0

    // Last resolved horizontal axes, held through degenerate poses (screen facing straight down).
    private var forwardAxis = Vec3(0f, 0f, -1f)
    private var lateralAxis = Vec3(1f, 0f, 0f)

    var currentDrift: Vec2 = Vec2.ZERO
        private set

    /** Reset all internal state (call when the overlay (re)activates). */
    fun reset() {
        resetProjectedMotion()
        gravity = UPRIGHT_GRAVITY
        externalGravity = false
        gravitySeeded = false
        gravityEstimate = Vec3.ZERO
        forwardAxis = Vec3(0f, 0f, -1f)
        lateralAxis = Vec3(1f, 0f, 0f)
    }

    /**
     * Set the display rotation as quarter-turns counter-clockwise from its natural orientation
     * (`Surface.ROTATION_0..ROTATION_270` map to 0..3). Re-anchors which device axes count as
     * screen-top/right so landscape reading gets correct cues.
     */
    fun setScreenRotation(quarterTurns: Int) {
        val normalized = ((quarterTurns % 4) + 4) % 4
        if (normalized == screenRotation) return
        screenRotation = normalized
        when (normalized) {
            0 -> screenTop = Vec3(0f, 1f, 0f)
            1 -> screenTop = Vec3(1f, 0f, 0f)
            2 -> screenTop = Vec3(0f, -1f, 0f)
            else -> screenTop = Vec3(-1f, 0f, 0f)
        }
        // The smoothed/bias values are components in the previous screen basis. Reusing them after
        // rotation would mix two coordinate systems and can create a long-lived false cue.
        resetProjectedMotion()
        resolveAxes()
    }

    /** Feed a gravity-sensor sample (device frame, points away from the earth like a flat phone's +Z). */
    fun setGravity(gx: Float, gy: Float, gz: Float) {
        Vec3(gx, gy, gz).normalizedOrNull()?.let {
            gravity = it
            externalGravity = true
        }
    }

    /**
     * Pure mapping from vehicle acceleration to drift velocity. Exposed for direct testing of the
     * sign convention and gain scaling.
     */
    fun mapAccelToDrift(lateral: Float, longitudinal: Float, sensitivity: Float): Vec2 {
        val gain = config.minGain + sensitivity.coerceIn(0f, 1f) * (config.maxGain - config.minGain)
        // See sign convention above: forward -> +y (down), right -> -x (left).
        return Vec2(x = -gain * lateral, y = gain * longitudinal)
    }

    /**
     * Feed a sample from the linear-acceleration sensor (gravity already removed), device frame.
     * Returns the updated drift.
     */
    fun update(linX: Float, linY: Float, linZ: Float, sensitivity: Float, dt: Float): Vec2 {
        resolveAxes()
        val accel = Vec3(linX, linY, linZ)
        val rawLat = accel dot lateralAxis
        val rawLong = accel dot forwardAxis

        // Adaptive bias: slow mean of each axis, subtracted to cancel steady offsets.
        val biasAlpha = alpha(dt, config.biasTau)
        biasLat += biasAlpha * (rawLat - biasLat)
        biasLong += biasAlpha * (rawLong - biasLong)

        // Smooth the de-biased signal to remove high-frequency jitter.
        val accelAlpha = alpha(dt, config.accelTau)
        smoothLat += accelAlpha * ((rawLat - biasLat) - smoothLat)
        smoothLong += accelAlpha * ((rawLong - biasLong) - smoothLong)

        currentDrift = mapAccelToDrift(smoothLat, smoothLong, sensitivity)
        return currentDrift
    }

    /**
     * Low-pass a raw accelerometer sample purely to track the gravity direction. Used when the
     * device has a linear-acceleration sensor but no gravity sensor; ignored once [setGravity]
     * has provided a real gravity reading.
     */
    fun updateGravityEstimate(ax: Float, ay: Float, az: Float, dt: Float) {
        if (!gravitySeeded) {
            gravityEstimate = Vec3(ax, ay, az)
            gravitySeeded = true
        } else {
            gravityEstimate += (Vec3(ax, ay, az) - gravityEstimate) * alpha(dt, config.gravityTau)
        }
        if (!externalGravity) {
            gravityEstimate.normalizedOrNull()?.let { gravity = it }
        }
    }

    /**
     * Fallback for devices without `TYPE_LINEAR_ACCELERATION`: feed raw accelerometer (includes
     * gravity). A low-pass estimates gravity, which both defines the horizontal plane and is
     * subtracted before [update].
     */
    fun updateFromAccelerometer(ax: Float, ay: Float, az: Float, sensitivity: Float, dt: Float): Vec2 {
        updateGravityEstimate(ax, ay, az, dt)
        val lin = Vec3(ax, ay, az) - gravityEstimate
        return update(lin.x, lin.y, lin.z, sensitivity, dt)
    }

    /**
     * Derive the horizontal forward/lateral axes from the gravity direction and the screen basis.
     * Forward = horizontal projection of (screen-top + screen-back); lateral = forward × up. Holds
     * the previous axes when the projection is degenerate (screen facing straight up-back/down).
     */
    private fun resolveAxes() {
        val up = gravity
        val tiltVector = screenTop + SCREEN_BACK
        val horizontal = tiltVector - up * (tiltVector dot up)
        if (horizontal.magnitude < config.axisEpsilon) return
        val forward = horizontal.normalizedOrNull() ?: return
        val lateral = (forward cross up).normalizedOrNull() ?: return
        forwardAxis = forward
        lateralAxis = lateral
    }

    private fun resetProjectedMotion() {
        smoothLat = 0f
        smoothLong = 0f
        biasLat = 0f
        biasLong = 0f
        currentDrift = Vec2.ZERO
    }

    private companion object {
        /** Device -Z: out of the back of the screen, independent of display rotation. */
        val SCREEN_BACK = Vec3(0f, 0f, -1f)

        /** Gravity direction for the historical upright-portrait assumption (device +Y up). */
        val UPRIGHT_GRAVITY = Vec3(0f, 1f, 0f)

        /** Convert a time constant into a per-sample EMA coefficient for the given dt. */
        fun alpha(dt: Float, tau: Float): Float {
            if (tau <= 0f) return 1f
            val a = dt / (tau + dt)
            return a.coerceIn(0f, 1f)
        }
    }
}
