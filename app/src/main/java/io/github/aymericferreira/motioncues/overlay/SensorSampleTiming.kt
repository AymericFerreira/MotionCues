package io.github.aymericferreira.motioncues.overlay

/**
 * Tracks elapsed time independently for each sensor pipeline. Android delivers sensor types on
 * separate streams whose timestamps may interleave, so sharing a previous timestamp between them
 * makes the computed interval depend on callback ordering.
 */
internal class SensorSampleTiming(
    private val maxDriftDt: Float,
    private val maxDetectorDt: Float,
) {
    private var lastLinearTs = 0L
    private var lastAccelerometerTs = 0L
    private var lastDetectorTs = 0L

    fun reset() {
        lastLinearTs = 0L
        lastAccelerometerTs = 0L
        lastDetectorTs = 0L
    }

    fun linear(timestamp: Long): Float = elapsed(timestamp, lastLinearTs, maxDriftDt)
        .also { lastLinearTs = timestamp }

    fun accelerometer(timestamp: Long): Float = elapsed(timestamp, lastAccelerometerTs, maxDriftDt)
        .also { lastAccelerometerTs = timestamp }

    fun detector(timestamp: Long): Float = elapsed(timestamp, lastDetectorTs, maxDetectorDt)
        .also { lastDetectorTs = timestamp }

    private fun elapsed(now: Long, last: Long, maxDt: Float): Float {
        if (last == 0L) return 0f
        return ((now - last) / NANOS_PER_SECOND).coerceIn(0f, maxDt)
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000f
    }
}
