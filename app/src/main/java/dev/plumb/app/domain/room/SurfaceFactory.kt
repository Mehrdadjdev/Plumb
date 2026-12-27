package dev.plumb.app.domain.room

import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min


/** Converts raw planes to framed surfaces and keeps only plausible ones. */
object SurfaceFactory {
    const val MIN_WALL_AREA_M2 = 0.6f
    const val MIN_OPENING_AREA_M2 = 0.15f

    fun build(raw: List<RawPlane>): List<Surface> {
        val framed = raw.mapNotNull { frame(it) }
        val interior = interiorReference(framed)
        return framed.map { s ->
            if (s.kind == SurfaceKind.WALL || s.kind == SurfaceKind.DOOR || s.kind == SurfaceKind.WINDOW) {
                faceToward(s, interior)
            } else s
        }.filter { keep(it) }.sortedBy { it.id }
    }

    internal fun kindOf(semantic: String, facing: PlaneFacing): SurfaceKind = when (semantic) {
        "WALL", "VIRTUAL_WALL" -> if (facing == PlaneFacing.VERTICAL) SurfaceKind.WALL else SurfaceKind.OTHER
        "FLOOR" -> if (facing == PlaneFacing.HORIZONTAL_UP) SurfaceKind.FLOOR else SurfaceKind.OTHER
        "CEILING" -> if (facing != PlaneFacing.VERTICAL) SurfaceKind.CEILING else SurfaceKind.OTHER
        "DOOR" -> if (facing == PlaneFacing.VERTICAL) SurfaceKind.DOOR else SurfaceKind.OTHER
        "WINDOW", "OPENING" -> if (facing == PlaneFacing.VERTICAL) SurfaceKind.WINDOW else SurfaceKind.OTHER
        "TABLE", "SOFA", "CHAIR", "CABINET", "BED", "REFRIGERATOR", "WASHING_MACHINE" -> SurfaceKind.FURNITURE
        else -> SurfaceKind.OTHER
    }

    /**
     * Platform planes carry one shared room rotation; their local vertices are axis-aligned
     * with a zero extent along the plane normal. That axis, rotated, is the normal.
     */
    internal fun frame(p: RawPlane): Surface? {
        if (p.localVertices.size < 3) return null
        val minX = p.localVertices.minOf { it.x }; val maxX = p.localVertices.maxOf { it.x }
        val minY = p.localVertices.minOf { it.y }; val maxY = p.localVertices.maxOf { it.y }
        val minZ = p.localVertices.minOf { it.z }; val maxZ = p.localVertices.maxOf { it.z }
        val ex = maxX - minX; val ey = maxY - minY; val ez = maxZ - minZ
        val localCenter = Vec3((minX + maxX) / 2f, (minY + maxY) / 2f, (minZ + maxZ) / 2f)
        val kind = kindOf(p.semantic, p.facing)
        val (localNormal, localRight, _, w, h) = when {
            ez <= ex && ez <= ey -> Frame(Vec3.Z, Vec3.X, Vec3.UP, ex, ey)
            ex <= ey && ex <= ez -> Frame(Vec3.X, Vec3.Z, Vec3.UP, ez, ey)
            else -> Frame(Vec3.UP, Vec3.X, Vec3.Z, ex, ez)
        }
        val center = p.position + p.rotation.rotate(localCenter)
        var normal = p.rotation.rotate(localNormal).normalized()
        val up: Vec3
        val right: Vec3
        if (abs(normal.y) < 0.5f) {
            // Vertical surface: force a level frame regardless of local axis order.
            normal = Vec3(normal.x, 0f, normal.z).normalized()
            up = Vec3.UP
            right = (up cross normal).normalized()
        } else {
            normal = if (normal.y >= 0f) Vec3.UP else -Vec3.UP
            right = p.rotation.rotate(localRight).normalized()
            up = (normal cross right).normalized()
        }
        return Surface(p.id, kind, center, right, up, normal, w, h)
    }

    private data class Frame(val n: Vec3, val r: Vec3, val u: Vec3, val w: Float, val h: Float)

    /** A point that is inside the room: the mean of large wall centers, else the origin. */
    internal fun interiorReference(surfaces: List<Surface>): Vec3 {
        val walls = surfaces.filter { it.kind == SurfaceKind.WALL && it.area >= MIN_WALL_AREA_M2 }
        if (walls.isEmpty()) return Vec3.ZERO
        val sum = walls.fold(Vec3.ZERO) { acc, s -> acc + s.center }
        return sum * (1f / walls.size)
    }

    internal fun faceToward(s: Surface, interior: Vec3): Surface {
        val toInterior = Vec3(interior.x - s.center.x, 0f, interior.z - s.center.z)
        return if ((s.normal dot toInterior) >= 0f) s
        else s.copy(normal = -s.normal, right = -s.right)
    }

    private fun keep(s: Surface): Boolean = when (s.kind) {
        SurfaceKind.WALL -> s.area >= MIN_WALL_AREA_M2
        SurfaceKind.DOOR, SurfaceKind.WINDOW -> s.area >= MIN_OPENING_AREA_M2
        SurfaceKind.FLOOR, SurfaceKind.CEILING, SurfaceKind.FURNITURE -> true
        SurfaceKind.OTHER -> false
    }
}
