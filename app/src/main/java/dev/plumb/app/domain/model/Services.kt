package dev.plumb.app.domain.model

import kotlin.math.abs
import kotlin.math.hypot

/** What runs inside the wall. Drilling near either is dangerous. */
enum class ServiceKind(val label: String) {
    WATER("Water pipe"),
    POWER("Power cable"),
}

/** A point on a wall: offset from the wall centre along its width, and height above the floor, meters. */
data class WallPoint(val offset: Float, val height: Float)

/**
 * A pipe or cable hidden in a wall, traced by the user (or, later, imported from a building model).
 * Stored in wall coordinates so it follows the wall when tracking refines the plane.
 */
data class HiddenService(val id: String, val kind: ServiceKind, val wallId: String, val a: WallPoint, val b: WallPoint) {
    val length: Float get() = hypot(b.offset - a.offset, b.height - a.height)

    /** Shortest distance from [p] to this segment, meters. */
    fun distanceTo(p: WallPoint): Float {
        val dx = b.offset - a.offset
        val dy = b.height - a.height
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-8f) return hypot(p.offset - a.offset, p.height - a.height)
        val t = (((p.offset - a.offset) * dx + (p.height - a.height) * dy) / len2).coerceIn(0f, 1f)
        return hypot(p.offset - (a.offset + t * dx), p.height - (a.height + t * dy))
    }

    companion object {
        /** Real runs are horizontal or vertical: snap a traced segment within this ratio to the axis. */
        private const val AXIS_SNAP_RATIO = 0.2f

        /** Snaps [b] so the segment from [a] is exactly horizontal or vertical when it is nearly so. */
        fun snapToAxis(a: WallPoint, b: WallPoint): WallPoint {
            val dx = abs(b.offset - a.offset)
            val dy = abs(b.height - a.height)
            return when {
                dy <= dx * AXIS_SNAP_RATIO -> b.copy(height = a.height)
                dx <= dy * AXIS_SNAP_RATIO -> b.copy(offset = a.offset)
                else -> b
            }
        }
    }
}
