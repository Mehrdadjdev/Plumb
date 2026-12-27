package dev.plumb.app.domain.room

import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import kotlin.math.sqrt

/**
 * A wall the user marked by hand: two taps on the floor at its base, in tracking space. Used when
 * the headset gives no room data (no room setup yet, a custom emulator background) or misses a wall.
 * It becomes an ordinary [RawPlane] so layout, guesses and the install guide work unchanged.
 */
data class ManualWall(val id: String, val a: Vec3, val b: Vec3, val height: Float) {
    val length: Float get() = horizontalDistance(a, b)

    fun toRawPlane(): RawPlane {
        val right = Vec3(b.x - a.x, 0f, b.z - a.z).normalized()
        val forward = right cross Vec3.UP
        val half = length / 2f
        val h = height / 2f
        return RawPlane(
            id, "WALL", PlaneFacing.VERTICAL,
            Vec3((a.x + b.x) / 2f, a.y + h, (a.z + b.z) / 2f),
            Quat.fromBasis(right, Vec3.UP, forward),
            listOf(Vec3(-half, -h, 0f), Vec3(half, -h, 0f), Vec3(half, h, 0f), Vec3(-half, h, 0f)),
        )
    }

    companion object {
        const val ID_PREFIX = "hand-"
        const val DEFAULT_HEIGHT_M = 2.5f
        /** Shorter taps are treated as a double tap, not a wall. */
        const val MIN_LENGTH_M = 0.3f
        /** A tap this close to the first corner closes the room. */
        const val SNAP_M = 0.25f

        fun isManual(id: String?): Boolean = id?.startsWith(ID_PREFIX) == true
    }
}

object ManualRoom {
    /**
     * Raw planes for the hand-marked walls, plus a floor under them when the scan has no floor,
     * so the floor height comes from where the user tapped and not from a guess.
     */
    fun planes(walls: List<ManualWall>, scanned: List<RawPlane>): List<RawPlane> {
        if (walls.isEmpty()) return emptyList()
        val out = walls.map { it.toRawPlane() }.toMutableList()
        if (scanned.none { it.semantic == "FLOOR" }) out += floorUnder(walls)
        return out
    }

    private fun floorUnder(walls: List<ManualWall>): RawPlane {
        val pts = walls.flatMap { listOf(it.a, it.b) }
        val minX = pts.minOf { it.x } - 0.5f; val maxX = pts.maxOf { it.x } + 0.5f
        val minZ = pts.minOf { it.z } - 0.5f; val maxZ = pts.maxOf { it.z } + 0.5f
        val y = pts.minOf { it.y }
        val c = Vec3((minX + maxX) / 2f, y, (minZ + maxZ) / 2f)
        val hx = (maxX - minX) / 2f; val hz = (maxZ - minZ) / 2f
        return RawPlane(
            "${ManualWall.ID_PREFIX}floor", "FLOOR", PlaneFacing.HORIZONTAL_UP, c, Quat.IDENTITY,
            listOf(Vec3(-hx, 0f, -hz), Vec3(hx, 0f, -hz), Vec3(hx, 0f, hz), Vec3(-hx, 0f, hz)),
        )
    }
}

internal fun horizontalDistance(a: Vec3, b: Vec3): Float {
    val dx = a.x - b.x; val dz = a.z - b.z
    return sqrt(dx * dx + dz * dz)
}
