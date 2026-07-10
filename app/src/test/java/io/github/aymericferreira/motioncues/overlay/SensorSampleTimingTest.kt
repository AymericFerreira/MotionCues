package io.github.aymericferreira.motioncues.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class SensorSampleTimingTest {

    private val timing = SensorSampleTiming(maxDriftDt = 0.1f, maxDetectorDt = 0.5f)

    @Test fun `interleaved accelerometer events do not change linear elapsed time`() {
        assertEquals(0f, timing.linear(1_000_000_000L), 0f)
        assertEquals(0f, timing.accelerometer(1_010_000_000L), 0f)
        assertEquals(0.02f, timing.linear(1_020_000_000L), 1e-6f)
    }

    @Test fun `detector uses an independent wider clamp`() {
        assertEquals(0f, timing.detector(1_000_000_000L), 0f)
        assertEquals(0f, timing.linear(1_000_000_000L), 0f)
        assertEquals(0.5f, timing.detector(2_000_000_000L), 1e-6f)
        assertEquals(0.1f, timing.linear(2_000_000_000L), 1e-6f)
    }

    @Test fun `reset discards stale timestamps`() {
        timing.linear(1_000_000_000L)
        timing.reset()
        assertEquals(0f, timing.linear(2_000_000_000L), 0f)
    }
}
