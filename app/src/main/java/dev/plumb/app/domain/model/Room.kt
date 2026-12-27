package dev.plumb.app.domain.model

import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What a detected surface is, after sanity-filtering the noisy semantic label. */
enum class SurfaceKind(val label: String) {
    WALL("Wall"),
    FLOOR("Floor"),
    CEILING("Ceiling"),
    DOOR("Door"),
    WINDOW("Window"),
    FURNITURE("Furniture"),
    OTHER("Other"),
}

/** Plane orientation as reported by the platform. */
enum class PlaneFacing { VERTICAL, HORIZONTAL_UP, HORIZONTAL_DOWN, UNKNOWN }

/** Platform-neutral copy of one detected plane, in tracking space. */
data class RawPlane(
    val id: String,
    val semantic: String,
    val facing: PlaneFacing,
    val position: Vec3,
    val rotation: Quat,
    val localVertices: List<Vec3>,
)

/**
 * A detected rectangle with an explicit frame: [right] runs along the surface, [up] is its
 * in-plane vertical, [normal] points into the room. [center] is the rectangle center.
 */
data class Surface(
    val id: String,
    val kind: SurfaceKind,
    val center: Vec3,
    val right: Vec3,
    val up: Vec3,
    val normal: Vec3,
    val width: Float,
    val height: Float,
) {
    val area: Float get() = width * height
    val bottomY: Float get() = center.y - abs(up.y) * height / 2f
    val topY: Float get() = center.y + abs(up.y) * height / 2f

    /** Signed distance of [p] from the surface plane (positive = room side). */
    fun distance(p: Vec3): Float = (p - center) dot normal

    /** Along-surface coordinate of [p], measured from the surface center, in meters. */
    fun along(p: Vec3): Float = (p - center) dot right

    fun leftEnd(): Vec3 = center - right * (width / 2f)
    fun rightEnd(): Vec3 = center + right * (width / 2f)
}

/** Immutable room snapshot used by the layout and install planners. */
data class RoomModel(val surfaces: List<Surface>) {
    val walls: List<Surface> get() = surfaces.filter { it.kind == SurfaceKind.WALL }.sortedByDescending { it.area }
    val openings: List<Surface> get() = surfaces.filter { it.kind == SurfaceKind.DOOR || it.kind == SurfaceKind.WINDOW }
    fun count(kind: SurfaceKind) = surfaces.count { it.kind == kind }
    fun surface(id: String?) = surfaces.firstOrNull { it.id == id }

    /** Floor height: detected floor plane if any, else the lowest wall bottom, else 0. */
    val floorY: Float
        get() = surfaces.filter { it.kind == SurfaceKind.FLOOR }.minOfOrNull { it.center.y }
            ?: walls.minOfOrNull { it.bottomY }?.let { min(it, 0f) }
            ?: 0f

    val floorAreaM2: Float get() = surfaces.filter { it.kind == SurfaceKind.FLOOR }.sumOf { it.area.toDouble() }.toFloat()

    /** Openings that sit on [wall]: close to its plane and overlapping its extent. */
    fun openingsOn(wall: Surface): List<Opening> = openings.mapNotNull { o ->
        val d = abs(wall.distance(o.center))
        val a = wall.along(o.center)
        val half = o.width / 2f
        if (d > OPENING_PLANE_TOLERANCE_M) return@mapNotNull null
        if (a + half < -wall.width / 2f || a - half > wall.width / 2f) return@mapNotNull null
        Opening(o.id, o.kind, a - half, a + half, o.bottomY, max(o.topY, o.bottomY + 0.05f))
    }

    companion object {
        const val OPENING_PLANE_TOLERANCE_M = 0.35f
        val EMPTY = RoomModel(emptyList())
    }
}

/** An opening projected onto a wall: along-wall interval and absolute height interval. */
data class Opening(val id: String, val kind: SurfaceKind, val start: Float, val end: Float, val bottomY: Float, val topY: Float)
