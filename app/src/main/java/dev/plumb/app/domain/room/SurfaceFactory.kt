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

    /** Plane-only room surfaces (no mesh refinement); see [RoomBuilder] for the full pipeline. */
    fun build(raw: List<RawPlane>): List<Surface> = RoomBuilder.build(raw).surfaces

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

    /**
     * Turns each vertical surface toward the side the viewer was actually on. Every head sample
     * that can see the surface (no other wall in between, top view) votes for its side; with no
     * usable sample, falls back to [fallback].
     */
    internal fun orient(surfaces: List<Surface>, viewers: List<Vec3>, fallback: Vec3): List<Surface> {
        val blockers = surfaces.filter { it.kind == SurfaceKind.WALL && abs(it.normal.y) < 0.5f }
        return surfaces.map { s ->
            if (abs(s.normal.y) >= 0.5f || s.kind == SurfaceKind.FURNITURE || s.kind == SurfaceKind.SHELF) return@map s
            var vote = 0f
            viewers.forEach { p ->
                val d = s.distance(Vec3(p.x, s.center.y, p.z))
                if (abs(d) < 0.05f) return@forEach
                val seen = blockers.none { b -> b.id != s.id && crosses(p, s.center, b) }
                if (seen) vote += if (d > 0f) 1f else -1f
            }
            when {
                vote > 0f -> s
                vote < 0f -> s.copy(normal = -s.normal, right = -s.right, insetStart = s.insetEnd, insetEnd = s.insetStart)
                else -> faceToward(s, viewers.firstOrNull() ?: fallback)
            }
        }
    }

    /** Top-view segment [p]–[q] crosses wall [b] (shrunk 5 cm at each end). */
    private fun crosses(p: Vec3, q: Vec3, b: Surface): Boolean {
        val a1 = b.center - b.right * (b.width / 2f - 0.05f); val a2 = b.center + b.right * (b.width / 2f - 0.05f)
        fun side(o: Vec3, x: Vec3, y: Vec3) = (x.x - o.x) * (y.z - o.z) - (x.z - o.z) * (y.x - o.x)
        val d1 = side(a1, a2, p); val d2 = side(a1, a2, q); val d3 = side(p, q, a1); val d4 = side(p, q, a2)
        return d1 * d2 < 0f && d3 * d4 < 0f
    }

    internal fun faceToward(s: Surface, interior: Vec3): Surface {
        val toInterior = Vec3(interior.x - s.center.x, 0f, interior.z - s.center.z)
        return if ((s.normal dot toInterior) >= 0f) s
        else s.copy(normal = -s.normal, right = -s.right, insetStart = s.insetEnd, insetEnd = s.insetStart)
    }

    internal fun keep(s: Surface): Boolean = when (s.kind) {
        SurfaceKind.WALL -> s.area >= MIN_WALL_AREA_M2
        SurfaceKind.DOOR, SurfaceKind.WINDOW -> s.area >= MIN_OPENING_AREA_M2
        SurfaceKind.FLOOR, SurfaceKind.CEILING, SurfaceKind.FURNITURE, SurfaceKind.NICHE_SIDE, SurfaceKind.SHELF -> true
        SurfaceKind.OTHER -> false
    }
}
