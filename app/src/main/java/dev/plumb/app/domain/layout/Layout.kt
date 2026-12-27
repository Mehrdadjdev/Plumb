package dev.plumb.app.domain.layout

import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.CurvedWall
import dev.plumb.app.domain.model.Opening
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.SurfaceKind
import kotlin.math.abs
import kotlin.math.roundToInt

/** How a unit is fixed: standing on the floor, hung at a standard height, or at the tapped height. */
enum class Mount { FLOOR, WALL, FREE }

/** A parametric product. Dimensions in meters; [defaultBottomM] is height above floor. */
data class CatalogItem(
    val id: String,
    val name: String,
    val mount: Mount,
    val width: Float,
    val height: Float,
    val depth: Float,
    val defaultBottomM: Float,
    val priceEur: Int,
    val finish: Finish,
)

enum class Finish { OAK, WHITE, GRAPHITE }

/** One unit placed on a wall. [offset] is the along-wall center from the wall center. */
data class PlacedUnit(
    val id: String,
    val item: CatalogItem,
    val wallId: String,
    val offset: Float,
    val bottom: Float,
) {
    val left: Float get() = offset - item.width / 2f
    val right: Float get() = offset + item.width / 2f
    val top: Float get() = bottom + item.height
}

/** Why a unit position is not buildable as is. */
sealed interface Conflict {
    val unitId: String
    val message: String

    data class BlocksOpening(override val unitId: String, val kind: SurfaceKind) : Conflict {
        override val message = if (kind == SurfaceKind.DOOR) "Blocks the door opening" else "Overlaps the window"
    }
    data class Overlaps(override val unitId: String, val otherId: String) : Conflict {
        override val message = "Overlaps another unit"
    }
    data class OffWall(override val unitId: String) : Conflict {
        override val message = "Extends past the detected wall"
    }
    data class NearService(override val unitId: String, val kind: dev.plumb.app.domain.model.ServiceKind, val distanceCm: Int) : Conflict {
        override val message = "Fixing hole $distanceCm cm from a ${kind.label.lowercase()}"
    }
    /** A fixing hole inside a zone guessed from fittings: a warning, not a measured hazard. */
    data class InGuessedZone(override val unitId: String, val kind: dev.plumb.app.domain.model.ServiceKind) : Conflict {
        override val message = "Fixing hole in a guessed ${kind.label.lowercase()} zone, check with a detector"
    }
    data class HitsFurniture(override val unitId: String, val surfaceId: String) : Conflict {
        override val message = "Runs into existing furniture"
    }
    data class HitsWall(override val unitId: String, val surfaceId: String) : Conflict {
        override val message = "Runs into another wall"
    }
    data class HitsShelf(override val unitId: String, val surfaceId: String) : Conflict {
        override val message = "Runs into a built-in shelf"
    }
    data class HitsCurve(override val unitId: String, val curveId: String) : Conflict {
        override val message = "Runs into a curved wall"
    }
}

/** Unit pose in tracking space, derived from wall frame + layout numbers. */
data class UnitPose(val center: Vec3, val right: Vec3, val up: Vec3, val normal: Vec3)

/** Pure placement rules for wall-mounted products. */
object LayoutEngine {
    const val GRID_M = 0.01f
    const val SNAP_M = 0.05f
    const val WALL_GAP_M = 0.003f
    const val DOOR_CLEAR_HEIGHT_M = 2.1f

    /** Snapped placement for a tap on [wall] at [hit] (tracking space). */
    fun place(
        id: String,
        item: CatalogItem,
        wall: Surface,
        hit: Vec3,
        floorY: Float,
        existing: List<PlacedUnit>,
    ): PlacedUnit {
        val rawOffset = wall.along(hit)
        val bottom = when (item.mount) {
            Mount.FLOOR, Mount.WALL -> item.defaultBottomM
            Mount.FREE -> snap(hit.y - floorY - item.height / 2f)
        }
        val unit = PlacedUnit(id, item, wall.id, clampOnWall(snap(rawOffset), item.width, wall), bottom)
        val others = existing.filter { it.wallId == wall.id && it.id != id }
        return resolveOverlap(snapToNeighbours(unit, others, wall), others, wall)
    }

    /**
     * If [u] overlaps a unit in the same height band, slide it flush to the nearer free side.
     * Gives up (keeps the overlap, reported as a conflict) when neither side fits on the wall.
     */
    internal fun resolveOverlap(u: PlacedUnit, others: List<PlacedUnit>, wall: Surface): PlacedUnit {
        var cur = u
        repeat(others.size + 1) {
            val hit = others.firstOrNull { overlaps(cur, it) } ?: return cur
            val leftC = hit.left - cur.item.width / 2f
            val rightC = hit.right + cur.item.width / 2f
            val lo = wall.usableStart + cur.item.width / 2f
            val hi = wall.usableEnd - cur.item.width / 2f
            val candidates = listOf(leftC, rightC)
                .filter { it >= lo - 0.001f && it <= hi + 0.001f }
                .sortedBy { abs(it - u.offset) }
            val next = candidates.map { cur.copy(offset = it) }.firstOrNull { c -> others.none { overlaps(c, it) } }
                ?: candidates.firstOrNull()?.let { cur.copy(offset = it) }
                ?: return cur
            if (next.offset == cur.offset) return cur
            cur = next
        }
        return cur
    }

    /** Moves a unit along its wall by [delta] meters, keeping it on the wall. */
    fun nudge(unit: PlacedUnit, delta: Float, wall: Surface): PlacedUnit =
        unit.copy(offset = clampOnWall(snap(unit.offset + delta), unit.item.width, wall))

    /** Raises or lowers a hung unit by [delta] meters (floor units stay on the floor). */
    fun raise(unit: PlacedUnit, delta: Float): PlacedUnit =
        if (unit.item.mount == Mount.FLOOR) unit else unit.copy(bottom = snap((unit.bottom + delta).coerceIn(0f, 2.6f)))

    fun conflicts(units: List<PlacedUnit>, room: RoomModel): List<Conflict> {
        val out = mutableListOf<Conflict>()
        val floorY = room.floorY
        val furniture = room.surfaces.filter { it.kind == SurfaceKind.FURNITURE }
        val otherWalls = room.solidWalls
        val shelves = room.shelves
        units.groupBy { it.wallId }.forEach { (wallId, onWall) ->
            val wall = room.surface(wallId) ?: return@forEach
            val openings = room.openingsOn(wall)
            onWall.forEach { u ->
                if (u.left < wall.usableStart - 0.005f || u.right > wall.usableEnd + 0.005f) out += Conflict.OffWall(u.id)
                openings.firstOrNull { o -> blocks(u, o, floorY) }?.let { out += Conflict.BlocksOpening(u.id, it.kind) }
                onWall.firstOrNull { o -> o.id != u.id && overlaps(u, o) }?.let { out += Conflict.Overlaps(u.id, it.id) }
                val pose = pose(u, wall, floorY)
                furniture.firstOrNull { f -> intersects(u, pose, f) }?.let { out += Conflict.HitsFurniture(u.id, it.id) }
                otherWalls.firstOrNull { w -> w.id != wallId && intersects(u, pose, w, WALL_TOLERANCE_M) }?.let { out += Conflict.HitsWall(u.id, it.id) }
                shelves.firstOrNull { f -> intersects(u, pose, f) }?.let { out += Conflict.HitsShelf(u.id, it.id) }
                room.curves.firstOrNull { c -> hitsCurve(u, pose, c, floorY) }?.let { out += Conflict.HitsCurve(u.id, it.id) }
            }
        }
        return out
    }

    /**
     * True when the detected furniture surface [f] passes through the unit's volume. The surface
     * is sampled on a small grid and each sample is tested against the unit's oriented box,
     * shrunk by [FURNITURE_TOLERANCE_M] so units that merely touch a surface are not flagged.
     */
    internal fun intersects(u: PlacedUnit, pose: UnitPose, f: Surface, tolerance: Float = FURNITURE_TOLERANCE_M): Boolean {
        val hw = u.item.width / 2f - tolerance
        val hh = u.item.height / 2f - tolerance
        val hd = u.item.depth / 2f - tolerance
        if (hw <= 0f || hh <= 0f || hd <= 0f) return false
        val n = FURNITURE_SAMPLES
        for (i in 0 until n) for (j in 0 until n) {
            val a = (i + 0.5f) / n - 0.5f
            val b = (j + 0.5f) / n - 0.5f
            val p = f.center + f.right * (a * f.width) + f.up * (b * f.height)
            val d = p - pose.center
            if (abs(d dot pose.right) < hw && abs(d dot pose.up) < hh && abs(d dot pose.normal) < hd) return true
        }
        return false
    }

    /** True when a point of the curved run lies inside the unit's footprint (top view) and height band. */
    internal fun hitsCurve(u: PlacedUnit, pose: UnitPose, c: CurvedWall, floorY: Float): Boolean {
        val uBottom = floorY + u.bottom
        if (uBottom + u.item.height < c.bottomY + 0.02f || uBottom > c.topY - 0.02f) return false
        val hw = u.item.width / 2f - WALL_TOLERANCE_M
        val hd = u.item.depth / 2f - WALL_TOLERANCE_M
        if (hw <= 0f || hd <= 0f) return false
        c.points.zipWithNext().forEach { (a, b) ->
            for (k in 0..4) {
                val t = k / 4f
                val p = Vec3(a.x + (b.x - a.x) * t, pose.center.y, a.z + (b.z - a.z) * t)
                val d = p - pose.center
                if (abs(d dot pose.right) < hw && abs(d dot pose.normal) < hd) return true
            }
        }
        return false
    }

    const val FURNITURE_TOLERANCE_M = 0.02f

    /** Neighbouring wall planes overlap by up to ~2 cm in real scans (measured in the emulator room). */
    const val WALL_TOLERANCE_M = 0.03f
    private const val FURNITURE_SAMPLES = 7

    fun pose(unit: PlacedUnit, wall: Surface, floorY: Float): UnitPose {
        val centerY = floorY + unit.bottom + unit.item.height / 2f
        val base = wall.center + wall.right * unit.offset
        val center = Vec3(base.x, centerY, base.z) + wall.normal * (unit.item.depth / 2f + WALL_GAP_M)
        return UnitPose(center, wall.right, wall.up, wall.normal)
    }

    /** Distance from the wall's left end to the unit's left side, in meters. */
    fun fromLeftEnd(unit: PlacedUnit, wall: Surface): Float = unit.left - wall.usableStart

    internal fun blocks(u: PlacedUnit, o: Opening, floorY: Float): Boolean {
        val alongOverlap = u.left < o.end - 0.005f && u.right > o.start + 0.005f
        if (!alongOverlap) return false
        val uBottom = floorY + u.bottom
        val uTop = floorY + u.top
        val oTop = if (o.kind == SurfaceKind.DOOR) maxOf(o.topY, floorY + DOOR_CLEAR_HEIGHT_M) else o.topY
        val oBottom = if (o.kind == SurfaceKind.DOOR) floorY else o.bottomY
        return uBottom < oTop - 0.005f && uTop > oBottom + 0.005f
    }

    internal fun overlaps(a: PlacedUnit, b: PlacedUnit): Boolean =
        a.left < b.right - 0.002f && a.right > b.left + 0.002f && a.bottom < b.top - 0.002f && a.top > b.bottom + 0.002f

    internal fun snap(v: Float): Float = (v / GRID_M).roundToInt() * GRID_M

    private fun clampOnWall(offset: Float, width: Float, wall: Surface): Float {
        val lo = wall.usableStart + width / 2f
        val hi = wall.usableEnd - width / 2f
        return if (hi < lo) (wall.usableStart + wall.usableEnd) / 2f else offset.coerceIn(lo, hi)
    }

    /** Flush-snaps a unit to a neighbour edge (same height band) within [SNAP_M]. */
    private fun snapToNeighbours(u: PlacedUnit, others: List<PlacedUnit>, wall: Surface): PlacedUnit {
        var best = u
        var bestDist = SNAP_M
        others.filter { o -> u.bottom < o.top && u.top > o.bottom || o.item.mount == u.item.mount }.forEach { o ->
            val toRightOfO = o.right + u.item.width / 2f
            val toLeftOfO = o.left - u.item.width / 2f
            listOf(toRightOfO, toLeftOfO).forEach { c ->
                val d = abs(c - u.offset)
                if (d < bestDist) {
                    bestDist = d
                    best = u.copy(offset = clampOnWall(c, u.item.width, wall))
                }
            }
        }
        return best
    }
}
