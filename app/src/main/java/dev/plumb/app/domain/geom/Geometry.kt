package dev.plumb.app.domain.geom

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Pure-Kotlin vector in meters, kept free of SDK types so domain logic is JVM-testable. */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(this dot this)
    fun normalized(): Vec3 {
        val l = length()
        return if (l < EPS) this else this * (1f / l)
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val X = Vec3(1f, 0f, 0f)
        val Z = Vec3(0f, 0f, 1f)
        const val EPS = 1e-6f
    }
}

/** Unit quaternion (x, y, z, w), same component order as the SDK Quat. */
data class Quat(val x: Float, val y: Float, val z: Float, val w: Float) {
    fun rotate(v: Vec3): Vec3 {
        // v' = v + 2w(q×v) + 2(q×(q×v))
        val q = Vec3(x, y, z)
        val t = (q cross v) * 2f
        return v + t * w + (q cross t)
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)

        /** Rotation whose local X/Y/Z axes map to the given orthonormal [right]/[up]/[forward]. */
        fun fromBasis(right: Vec3, up: Vec3, forward: Vec3): Quat {
            val m00 = right.x; val m01 = up.x; val m02 = forward.x
            val m10 = right.y; val m11 = up.y; val m12 = forward.y
            val m20 = right.z; val m21 = up.z; val m22 = forward.z
            val trace = m00 + m11 + m22
            return if (trace > 0f) {
                val s = sqrt(trace + 1f) * 2f
                Quat((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
            } else if (m00 > m11 && m00 > m22) {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                Quat(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
            } else if (m11 > m22) {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                Quat((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
            } else {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                Quat((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
            }
        }
    }
}

internal fun maxAbs(values: List<Float>): Float = values.fold(0f) { acc, v -> max(acc, abs(v)) }
