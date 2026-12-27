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
    /** Side return, header or soffit of a recess: an obstacle, never a mounting wall. */
    NICHE_SIDE("Niche side"),
    /** A built-in shelf board inside a recess. */
    SHELF("Shelf"),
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

/** Platform-neutral copy of one environment mesh chunk; [label] is its majority semantic. */
data class RawMesh(
    val id: String,
    val label: String,
    val position: Vec3,
    val rotation: Quat,
    val vertices: List<Vec3>,
    val indices: List<Int>,
)

/**
 * A curved run of wall found in the environment mesh, as a top-view polyline at tracking-space
 * x/z (y of [points] is ignored). [radiusM] is the fitted bend radius.
 */
data class CurvedWall(
    val id: String,
    val points: List<Vec3>,
    val bottomY: Float,
    val topY: Float,
    val radiusM: Float,
) {
    val length: Float get() = points.zipWithNext().sumOf { (a, b) -> Vec3(b.x - a.x, 0f, b.z - a.z).length().toDouble() }.toFloat()
}

/**
 * A recess in a wall: [backWallId] is its back face. [start]/[end] are along the back wall
 * (from its center), [depth] is how far it is set back, heights are absolute. [shelfYs] are
 * the built-in shelf boards found inside, bottom to top.
 */
data class Niche(
    val id: String,
    val backWallId: String,
    val start: Float,
    val end: Float,
    val depth: Float,
    val bottomY: Float,
    val topY: Float,
    val shelfYs: List<Float>,
    val partIds: List<String>,
) {
    val width: Float get() = end - start
}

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
    /**
     * Meters at the left/right end that the environment mesh shows are not flat wall (a rounded
     * corner, for example). The frame stays as the plane reported it, so unit offsets keep
     * their meaning when the mesh arrives after the planes.
     */
    val insetStart: Float = 0f,
    val insetEnd: Float = 0f,
) {
    val area: Float get() = width * height
    /** Along-surface start/end of the usable flat part, from the center. */
    val usableStart: Float get() = -width / 2f + insetStart
    val usableEnd: Float get() = width / 2f - insetEnd
    val usableWidth: Float get() = usableEnd - usableStart
    val bottomY: Float get() = center.y - abs(up.y) * height / 2f
    val topY: Float get() = center.y + abs(up.y) * height / 2f

    /** Signed distance of [p] from the surface plane (positive = room side). */
    fun distance(p: Vec3): Float = (p - center) dot normal

    /** Along-surface coordinate of [p], measured from the surface center, in meters. */
    fun along(p: Vec3): Float = (p - center) dot right

    fun leftEnd(): Vec3 = center + right * usableStart
    fun rightEnd(): Vec3 = center + right * usableEnd
}

/** Immutable room snapshot used by the layout and install planners. */
data class RoomModel(
    val surfaces: List<Surface>,
    val curves: List<CurvedWall> = emptyList(),
    val niches: List<Niche> = emptyList(),
) {
    val walls: List<Surface> get() = surfaces.filter { it.kind == SurfaceKind.WALL }.sortedByDescending { it.area }
    /** Everything a unit must not run into: walls plus the sides and headers of recesses. */
    val solidWalls: List<Surface> get() = surfaces.filter { it.kind == SurfaceKind.WALL || it.kind == SurfaceKind.NICHE_SIDE }
    val shelves: List<Surface> get() = surfaces.filter { it.kind == SurfaceKind.SHELF }
    fun nicheOn(wallId: String?) = niches.firstOrNull { it.backWallId == wallId }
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
