package io.github.aymericferreira.motioncues.motion

import io.github.aymericferreira.motioncues.model.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MotionEngineTest {

    private val engine = MotionEngine()

    // ---- Sign convention (pure mapping) ----

    @Test fun `forward acceleration drifts dots down`() {
        val d = engine.mapAccelToDrift(lateral = 0f, longitudinal = 3f, sensitivity = 1f)
        assertTrue("expected downward drift (+y), got $d", d.y > 0f)
        assertEquals(0f, d.x, 1e-6f)
    }

    @Test fun `braking drifts dots up`() {
        val d = engine.mapAccelToDrift(lateral = 0f, longitudinal = -3f, sensitivity = 1f)
        assertTrue("expected upward drift (-y), got $d", d.y < 0f)
    }

    @Test fun `rightward acceleration drifts dots left`() {
        val d = engine.mapAccelToDrift(lateral = 3f, longitudinal = 0f, sensitivity = 1f)
        assertTrue("expected leftward drift (-x), got $d", d.x < 0f)
        assertEquals(0f, d.y, 1e-6f)
    }

    @Test fun `higher sensitivity yields larger drift`() {
        val low = engine.mapAccelToDrift(0f, 3f, sensitivity = 0.1f).magnitude
        val high = engine.mapAccelToDrift(0f, 3f, sensitivity = 0.9f).magnitude
        assertTrue("high($high) should exceed low($low)", high > low)
    }

    // ---- Full pipeline (filtering + decay) ----

    @Test fun `sustained forward accel produces downward drift then idle decays to near zero`() {
        engine.reset()
        val dt = 0.02f
        // 1.5s of forward acceleration: upright phone, forward travel is device -Z.
        repeat(75) { engine.update(linX = 0f, linY = 0f, linZ = -3f, sensitivity = 1f, dt = dt) }
        val peak = engine.currentDrift
        assertTrue("expected downward drift during accel, got $peak", peak.y > 0.05f)

        // 24s of stillness -> drift should decay back toward zero.
        repeat(1200) { engine.update(0f, 0f, 0f, sensitivity = 1f, dt = dt) }
        val idle = engine.currentDrift
        assertTrue("idle drift ${idle.magnitude} should be small", idle.magnitude < 0.02f)
        assertTrue("idle drift should be far below peak", idle.magnitude < 0.2f * peak.magnitude)
    }

    @Test fun `accelerometer fallback removes gravity so a parked phone barely drifts`() {
        engine.reset()
        val dt = 0.02f
        // Constant 1g along device Y (upright phone), no motion.
        repeat(200) { engine.updateFromAccelerometer(ax = 0f, ay = 9.81f, az = 0f, sensitivity = 1f, dt = dt) }
        assertTrue("parked drift ${engine.currentDrift.magnitude} should be ~0", engine.currentDrift.magnitude < 0.01f)
    }

    @Test fun `accelerometer fallback still reacts to a real acceleration transient`() {
        engine.reset()
        val dt = 0.02f
        repeat(300) { engine.updateFromAccelerometer(0f, 9.81f, 0f, 1f, dt) } // settle gravity
        // Add a forward (device -Z) acceleration on top of gravity.
        repeat(40) { engine.updateFromAccelerometer(0f, 9.81f, -3f, 1f, dt) }
        assertTrue("expected downward drift transient, got ${engine.currentDrift}", engine.currentDrift.y > 0.02f)
    }

    @Test fun `zero input keeps drift at zero`() {
        engine.reset()
        repeat(50) { engine.update(0f, 0f, 0f, 0.5f, 0.02f) }
        assertEquals(0f, engine.currentDrift.magnitude, 1e-4f)
    }

    // ---- Orientation handling (gravity-derived axes) ----

    /** Run 1s of a constant linear-acceleration signal and return the resulting drift. */
    private fun driftAfterOneSecond(x: Float, y: Float, z: Float) = run {
        repeat(50) { engine.update(x, y, z, sensitivity = 1f, dt = 0.02f) }
        engine.currentDrift
    }

    @Test fun `phone flat on a lap still gets a full forward cue`() {
        engine.reset()
        engine.setGravity(0f, 0f, 9.81f) // screen up
        // Flat phone: world-forward is device +Y.
        val d = driftAfterOneSecond(0f, 3f, 0f)
        assertTrue("expected downward drift for flat phone, got $d", d.y > 0.05f)
        assertEquals("no lateral component expected", 0f, d.x, 1e-3f)
    }

    @Test fun `45 degree reading angle recovers the full acceleration magnitude`() {
        // Upright reference.
        engine.reset()
        val upright = driftAfterOneSecond(0f, 0f, -3f)

        // Tilted back 45°: gravity splits between +Y and +Z, forward accel splits between +Y and -Z.
        engine.reset()
        val c = 9.81f * 0.70710677f
        engine.setGravity(0f, c, c)
        val a = 3f * 0.70710677f
        val tilted = driftAfterOneSecond(0f, a, -a)

        assertTrue("expected downward drift at 45°, got $tilted", tilted.y > 0.05f)
        assertEquals(
            "tilted cue should match upright cue in strength",
            upright.magnitude, tilted.magnitude, 0.01f,
        )
    }

    @Test fun `lateral acceleration with a flat phone drifts dots left`() {
        engine.reset()
        engine.setGravity(0f, 0f, 9.81f)
        val d = driftAfterOneSecond(3f, 0f, 0f) // pushed right in device X = screen right
        assertTrue("expected leftward drift, got $d", d.x < -0.02f)
    }

    @Test fun `landscape rotation remaps forward to the rotated screen-top axis`() {
        engine.reset()
        engine.setScreenRotation(1) // Surface.ROTATION_90: screen-top is device +X
        engine.setGravity(0f, 0f, 9.81f) // flat
        val d = driftAfterOneSecond(3f, 0f, 0f) // accel along screen-top = forward
        assertTrue("expected downward drift in landscape, got $d", d.y > 0.05f)
        assertEquals("no lateral component expected", 0f, d.x, 1e-3f)
    }

    @Test fun `rotation clears filter components from the previous screen basis`() {
        engine.reset()
        repeat(50) { engine.update(0f, 0f, -3f, sensitivity = 1f, dt = 0.02f) }
        assertTrue(engine.currentDrift.magnitude > 0.05f)

        engine.setScreenRotation(1)

        assertEquals(Vec2.ZERO, engine.currentDrift)
        val afterRotation = engine.update(0f, 0f, 0f, sensitivity = 1f, dt = 0.02f)
        assertEquals(0f, afterRotation.magnitude, 1e-6f)
    }

    @Test fun `degenerate pose holds previous axes without exploding`() {
        engine.reset()
        // Gravity parallel to (screen-top + screen-back): the horizontal projection vanishes.
        engine.setGravity(0f, 0.70710677f * 9.81f, -0.70710677f * 9.81f)
        val d = driftAfterOneSecond(0f, 1f, -1f)
        assertTrue("drift must stay finite, got $d", abs(d.x) < 1f && abs(d.y) < 1f)
    }
}
