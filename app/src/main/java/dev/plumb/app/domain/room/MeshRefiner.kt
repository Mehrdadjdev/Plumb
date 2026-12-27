package dev.plumb.app.domain.room

import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.CurvedWall
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawMesh
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.SurfaceKind
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Uses the environment mesh to correct what planes cannot express: rounded corners (planes
 * stop at a sharp corner the real wall never reaches) and window walls that only exist as a
 * window mesh. Planes stay the primary source; the mesh only trims, bridges and adds.
 */
object MeshRefiner {
    /** A vertical mesh triangle seen from above: a segment [a]–[b] (y = 0) spanning a height band. */
    data class Facet(val a: Vec3, val b: Vec3, val bottomY: Float, val topY: Float, val label: String) {
        val length: Float get() = (b - a).length()
        val dir: Vec3 get() = (b - a).normalized()
        val height: Float get() = topY - bottomY
    }

    private const val VERTICAL_MAX_NY = 0.3f
    private const val PARALLEL_MIN_DOT = 0.97f
    private const val ON_PLANE_M = 0.05f
    private const val MAX_TRIM_M = 0.9f
    private const val MIN_SUPPORT_FRACTION = 0.5f
    private const val CURVE_FACET_MAX_M = 0.45f
    private const val CURVE_FACET_MIN_HEIGHT_M = 0.8f
    private const val CHAIN_JOIN_M = 0.03f
    private const val DUP_M = 0.025f
    private val CURVE_RADIUS_RANGE_M = 0.1f..3f
    private const val CURVE_MIN_CHORD_M = 0.15f
    private const val CURVE_MIN_TURN_DEG = 20f
    private const val CURVE_END_NEAR_WALL_M = 0.12f
    private const val GLASS_MIN_WIDTH_M = 1.0f
    private const val GLASS_WALL_SEARCH_M = 0.4f
    private const val CURTAIN_GLASS_SEARCH_M = 0.45f

    /** Vertical triangles of the meshes whose label is in [labels], deduplicated at 1 cm. */
    fun facets(meshes: List<RawMesh>, labels: Set<String>): List<Facet> {
        val seen = HashMap<String, Int>()
        val out = ArrayList<Facet>()
        meshes.filter { it.label in labels }.forEach { m ->
            val world = m.vertices.map { m.position + m.rotation.rotate(it) }
            var t = 0
            while (t + 2 < m.indices.size) {
                val i0 = m.indices[t]; val i1 = m.indices[t + 1]; val i2 = m.indices[t + 2]
                t += 3
                if (i0 !in world.indices || i1 !in world.indices || i2 !in world.indices) continue
                val p0 = world[i0]; val p1 = world[i1]; val p2 = world[i2]
                val n = (p1 - p0) cross (p2 - p0)
                val nl = n.length()
                if (nl < 1e-7f || abs(n.y) / nl > VERTICAL_MAX_NY) continue
                val pts = listOf(p0, p1, p2)
                var best = 0f; var a = p0; var b = p1
                for (i in 0 until 3) for (j in i + 1 until 3) {
                    val d = flat(pts[i] - pts[j]).length()
                    if (d > best) { best = d; a = pts[i]; b = pts[j] }
                }
                if (best < 0.01f) continue
                val fa = flat(a); val fb = flat(b)
                val bottom = min(p0.y, min(p1.y, p2.y)); val top = max(p0.y, max(p1.y, p2.y))
                val key = listOf(q(fa.x), q(fa.z), q(fb.x), q(fb.z)).let { k ->
                    if (k[0] < k[2] || (k[0] == k[2] && k[1] <= k[3])) k else listOf(k[2], k[3], k[0], k[1])
                }.joinToString(",") + "|${m.label}"
                // Two triangles of one quad share the segment: merge their height bands.
                val idx = seen[key]
                if (idx != null) {
                    out[idx] = out[idx].copy(bottomY = min(out[idx].bottomY, bottom), topY = max(out[idx].topY, top))
                    continue
                }
                seen[key] = out.size
                out += Facet(fa, fb, bottom, top, m.label)
            }
        }
        return out
    }

    /** Is [f] a piece of the flat face of [wall]? */
    internal fun supports(f: Facet, wall: Surface): Boolean {
        if (abs(f.dir dot wall.right) < PARALLEL_MIN_DOT) return false
        val a = Vec3(f.a.x, wall.center.y, f.a.z); val b = Vec3(f.b.x, wall.center.y, f.b.z)
        if (abs(wall.distance(a)) > ON_PLANE_M || abs(wall.distance(b)) > ON_PLANE_M) return false
        if (f.topY < wall.bottomY + 0.2f || f.bottomY > wall.topY - 0.2f) return false
        val s = min(wall.along(a), wall.along(b)); val e = max(wall.along(a), wall.along(b))
        return e > -wall.width / 2f - 0.02f && s < wall.width / 2f + 0.02f
    }

    /**
     * Shrinks each wall's usable range to where the mesh shows flat wall. Only trims ends, by at
     * most [MAX_TRIM_M], and only when the mesh supports enough of the wall to be trusted.
     */
    fun trimWalls(surfaces: List<Surface>, facets: List<Facet>): List<Surface> {
        val wallFacets = facets.filter { it.label == "WALL" }
        if (wallFacets.isEmpty()) return surfaces
        return surfaces.map { w ->
            if (w.kind != SurfaceKind.WALL) return@map w
            val spans = wallFacets.filter { supports(it, w) }.map { f ->
                val a = w.along(Vec3(f.a.x, w.center.y, f.a.z)); val b = w.along(Vec3(f.b.x, w.center.y, f.b.z))
                min(a, b).coerceAtLeast(-w.width / 2f) to max(a, b).coerceAtMost(w.width / 2f)
            }.filter { it.second > it.first }.sortedBy { it.first }
            if (spans.isEmpty()) return@map w
            val merged = ArrayList<Pair<Float, Float>>()
            spans.forEach { s ->
                val last = merged.lastOrNull()
                if (last != null && s.first <= last.second + 0.15f) merged[merged.size - 1] = last.first to max(last.second, s.second)
                else merged += s
            }
            val covered = merged.sumOf { (it.second - it.first).toDouble() }.toFloat()
            if (covered < MIN_SUPPORT_FRACTION * w.width) return@map w
            val insetStart = cm((merged.first().first + w.width / 2f).coerceIn(0f, MAX_TRIM_M))
            val insetEnd = cm((w.width / 2f - merged.last().second).coerceIn(0f, MAX_TRIM_M))
            // Ignore centimetre noise; a real rounded corner trims several centimetres.
            w.copy(
                insetStart = if (insetStart >= 0.04f) insetStart else 0f,
                insetEnd = if (insetEnd >= 0.04f) insetEnd else 0f,
            )
        }
    }

    /**
     * Curved runs: chains of short, tall wall facets that no flat wall explains and that start or
     * end at a wall's usable end, so only the room-facing skin of a thick wall is kept.
     */
    fun curves(surfaces: List<Surface>, facets: List<Facet>): List<CurvedWall> {
        val walls = surfaces.filter { it.kind == SurfaceKind.WALL }
        val cands = facets.filter { f ->
            f.label == "WALL" && f.length <= CURVE_FACET_MAX_M && f.height >= CURVE_FACET_MIN_HEIGHT_M && walls.none { supports(f, it) }
        }
        if (cands.isEmpty()) return emptyList()
        // Thick walls and duplicated skins give near-identical facets; keep one of each.
        val unique = ArrayList<Facet>()
        cands.forEach { f ->
            val dup = unique.any { u ->
                ((u.a - f.a).length() < DUP_M && (u.b - f.b).length() < DUP_M) || ((u.a - f.b).length() < DUP_M && (u.b - f.a).length() < DUP_M)
            }
            if (!dup) unique += f
        }
        val chains = chain(unique)
        val ends = walls.flatMap { w -> listOf(w.leftEnd(), w.rightEnd()).map { flat(it) } }
        return chains.mapNotNull { pts ->
            if (pts.size < 3) return@mapNotNull null
            val chord = (pts.last() - pts.first()).length()
            if (chord < CURVE_MIN_CHORD_M) return@mapNotNull null
            val first = (pts[1] - pts[0]).normalized(); val last = (pts[pts.size - 1] - pts[pts.size - 2]).normalized()
            val turn = Math.toDegrees(acos((first dot last).coerceIn(-1f, 1f).toDouble())).toFloat()
            if (turn < CURVE_MIN_TURN_DEG) return@mapNotNull null
            val nearWall = ends.any { (it - pts.first()).length() < CURVE_END_NEAR_WALL_M || (it - pts.last()).length() < CURVE_END_NEAR_WALL_M }
            if (!nearWall) return@mapNotNull null
            val members = cands.filter { f -> pts.any { (it - f.a).length() < CHAIN_JOIN_M } && pts.any { (it - f.b).length() < CHAIN_JOIN_M } }
            val bottom = members.minOfOrNull { it.bottomY } ?: return@mapNotNull null
            val top = members.maxOf { it.topY }
            val radius = circumradius(pts.first(), pts[pts.size / 2], pts.last())
            if (radius !in CURVE_RADIUS_RANGE_M) return@mapNotNull null
            val ordered = if (q(pts.first().x) * 1000 + q(pts.first().z) <= q(pts.last().x) * 1000 + q(pts.last().z)) pts else pts.reversed()
            CurvedWall(
                id = "curve:${q(ordered.first().x)}:${q(ordered.first().z)}:${q(ordered.last().x)}:${q(ordered.last().z)}",
                points = ordered.map { Vec3(cm(it.x), 0f, cm(it.z)) },
                bottomY = cm(bottom), topY = cm(top), radiusM = cm(radius),
            )
        }.sortedBy { it.id }
    }

    /** Radius of the circle through three top-view points. */
    internal fun circumradius(a: Vec3, b: Vec3, c: Vec3): Float {
        val ab = (b - a).length(); val bc = (c - b).length(); val ca = (a - c).length()
        val area2 = abs((b.x - a.x) * (c.z - a.z) - (c.x - a.x) * (b.z - a.z))
        return if (area2 < 1e-6f) Float.MAX_VALUE else ab * bc * ca / (2f * area2)
    }

    /** Orders facets into polylines by joining endpoints closer than [CHAIN_JOIN_M]. */
    private fun chain(facets: List<Facet>): List<List<Vec3>> {
        val unused = facets.toMutableList()
        val out = ArrayList<List<Vec3>>()
        while (unused.isNotEmpty()) {
            val seed = unused.removeAt(0)
            val pts = ArrayDeque(listOf(seed.a, seed.b))
            var grew = true
            while (grew) {
                grew = false
                val it = unused.iterator()
                while (it.hasNext()) {
                    val f = it.next()
                    // Never step back onto the previous point: that is a parallel skin, not a continuation.
                    fun forward(p: Vec3, prev: Vec3?) = prev == null || (p - prev).length() > CHAIN_JOIN_M
                    val prevLast = pts.elementAtOrNull(pts.size - 2); val prevFirst = pts.elementAtOrNull(1)
                    when {
                        (f.a - pts.last()).length() < CHAIN_JOIN_M && forward(f.b, prevLast) -> { pts.addLast(f.b); it.remove(); grew = true }
                        (f.b - pts.last()).length() < CHAIN_JOIN_M && forward(f.a, prevLast) -> { pts.addLast(f.a); it.remove(); grew = true }
                        (f.a - pts.first()).length() < CHAIN_JOIN_M && forward(f.b, prevFirst) -> { pts.addFirst(f.b); it.remove(); grew = true }
                        (f.b - pts.first()).length() < CHAIN_JOIN_M && forward(f.a, prevFirst) -> { pts.addFirst(f.a); it.remove(); grew = true }
                    }
                }
            }
            out += pts.toList()
        }
        return out
    }

    /**
     * Window walls. A large window mesh, or a large vertical curtain plane, with no flat wall right
     * behind it becomes a wall spanning floor to ceiling plus a window opening of its own size.
     * A window mesh in front of an existing wall only adds the opening when no window covers it.
     */
    fun glassWalls(
        surfaces: List<Surface>,
        raw: List<RawPlane>,
        meshes: List<RawMesh>,
        facets: List<Facet>,
        floorY: Float,
        ceilingY: Float,
    ): List<Surface> {
        val out = ArrayList<Surface>()
        val fromMesh = meshes.filter { it.label == "WINDOW" }.mapNotNull { m ->
            SurfaceFactory.frame(RawPlane("glass:${m.id}", "WINDOW", PlaneFacing.VERTICAL, m.position, m.rotation, m.vertices))
                ?.takeIf { abs(it.normal.y) < 0.5f }
        }
        val fromCurtains = raw.filter { it.semantic == "CURTAIN" && it.facing == PlaneFacing.VERTICAL }.mapNotNull { p ->
            SurfaceFactory.frame(p.copy(id = "glass:${p.id}", semantic = "WINDOW"))?.let { curtainGlass(it, facets) }
        }
        (fromMesh + fromCurtains).filter { it.width >= GLASS_MIN_WIDTH_M }.forEach { win ->
            val all = surfaces + out
            val covered = all.any { o -> (o.kind == SurfaceKind.WINDOW || o.kind == SurfaceKind.DOOR) && sameLine(o, win, 0.35f) && overlapFraction(win, o) > 0.5f }
            if (covered) return@forEach
            val wallBehind = all.any { w -> w.kind == SurfaceKind.WALL && sameLine(w, win, GLASS_WALL_SEARCH_M) && overlapFraction(win, w) > 0.5f }
            out += win.copy(kind = SurfaceKind.WINDOW)
            if (!wallBehind && ceilingY > floorY + 1.5f) {
                val c = Vec3(win.center.x, (floorY + ceilingY) / 2f, win.center.z)
                out += win.copy(id = win.id.replace("glass:", "glass-wall:"), kind = SurfaceKind.WALL, center = c, height = ceilingY - floorY)
            }
        }
        return out
    }

    /**
     * A curtain is glass only if the mesh shows no full-height wall behind it. When the mesh
     * shows a low sill there, the glass is moved onto the sill line and starts at its top.
     */
    private fun curtainGlass(curtain: Surface, facets: List<Facet>): Surface? {
        val behind = facets.filter { f ->
            f.label == "WALL" && abs(f.dir dot curtain.right) > PARALLEL_MIN_DOT &&
                abs(curtain.distance(Vec3((f.a.x + f.b.x) / 2f, curtain.center.y, (f.a.z + f.b.z) / 2f))) < CURTAIN_GLASS_SEARCH_M
        }
        fun coverage(list: List<Facet>): Float {
            val spans = list.map { f ->
                val a = curtain.along(Vec3(f.a.x, curtain.center.y, f.a.z)); val b = curtain.along(Vec3(f.b.x, curtain.center.y, f.b.z))
                max(min(a, b), -curtain.width / 2f) to min(max(a, b), curtain.width / 2f)
            }.filter { it.second > it.first }.sortedBy { it.first }
            var total = 0f; var end = -Float.MAX_VALUE
            spans.forEach { (s, e) -> if (e > end) { total += e - max(s, end); end = e } }
            return total / curtain.width
        }
        if (coverage(behind.filter { it.height >= 1.5f }) > 0.5f) return null
        val sill = behind.filter { it.topY < curtain.center.y }
        if (coverage(sill) < 0.3f) return curtain
        val shift = sill.map { f -> curtain.distance(Vec3((f.a.x + f.b.x) / 2f, curtain.center.y, (f.a.z + f.b.z) / 2f)) }.average().toFloat()
        val bottom = max(curtain.bottomY, sill.maxOf { it.topY })
        val top = curtain.topY
        val c = curtain.center + curtain.normal * shift
        return curtain.copy(center = Vec3(c.x, (bottom + top) / 2f, c.z), height = top - bottom)
    }

    /** Parallel and within [tol] of each other's plane. */
    private fun sameLine(a: Surface, b: Surface, tol: Float): Boolean =
        abs(a.normal dot b.normal) > 0.95f && abs(a.distance(b.center)) < tol

    /** Fraction of [a]'s along-extent covered by [b], measured on [a]'s axis. */
    private fun overlapFraction(a: Surface, b: Surface): Float {
        val c = a.along(b.center)
        val half = b.width / 2f * abs(b.right dot a.right)
        val s = max(-a.width / 2f, c - half); val e = min(a.width / 2f, c + half)
        return ((e - s) / a.width).coerceAtLeast(0f)
    }

    private fun flat(v: Vec3) = Vec3(v.x, 0f, v.z)
    private fun q(v: Float): Int = (v * 100f).roundToInt()
    internal fun cm(v: Float): Float = (v * 100f).roundToInt() / 100f
}
