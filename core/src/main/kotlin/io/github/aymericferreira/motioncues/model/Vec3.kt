package io.github.aymericferreira.motioncues.model

import kotlin.math.sqrt

/** Immutable 3D vector used for device-frame sensor math. Pure Kotlin, no Android types. */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)

    infix fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z

    infix fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x,
    )

    val magnitude: Float get() = sqrt(x * x + y * y + z * z)

    /** Unit vector in the same direction, or null if the magnitude is (near) zero. */
    fun normalizedOrNull(eps: Float = 1e-6f): Vec3? {
        val m = magnitude
        return if (m < eps) null else Vec3(x / m, y / m, z / m)
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
    }
}
