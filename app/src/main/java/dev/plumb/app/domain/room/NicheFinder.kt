package dev.plumb.app.domain.room

import dev.plumb.app.domain.model.Niche
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.SurfaceKind
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Groups the planes of a recess (back face, side returns, header) into one [Niche] and finds
 * the shelf boards inside it. The platform reports each face as an independent "wall"; without
 * grouping, the sides and header show up as tiny walls in the middle of the real one.
 */
object NicheFinder {
    private const val MIN_DEPTH_M = 0.12f
    private const val MAX_DEPTH_M = 0.9f
    private const val END_TOL_M = 0.15f
    private const val SIDE_DEPTH_TOL_M = 0.12f

    data class Result(val surfaces: List<Surface>, val niches: List<Niche>)

    /** [surfaces] must be interior-facing and include horizontal planes (shelf candidates). */
    fun find(surfaces: List<Surface>): Result {
        val walls = surfaces.filter { it.kind == SurfaceKind.WALL }
        val kindOverride = HashMap<String, SurfaceKind>()
        val niches = ArrayList<Niche>()
        walls.sortedByDescending { it.area }.forEach { back ->
            if (back.id in kindOverride) return@forEach
            val sides = walls.filter { s ->
                s.id != back.id && abs(s.normal dot back.normal) < 0.2f && isSideOf(s, back)
            }
            if (sides.isEmpty()) return@forEach
            val depth = sides.maxOf { it.width }
            val headers = walls.filter { h -> h.id != back.id && isInFront(h, back, depth) && isHeaderOf(h, back) }
            // A single side return is a step in the wall (an L corner), not a recess, unless a header closes it.
            if (sides.size < 2 && headers.isEmpty()) return@forEach
            val bottom = min(back.bottomY, sides.minOf { it.bottomY })
            val top = headers.minOfOrNull { it.bottomY }?.let { min(it, back.topY) } ?: back.topY
            val shelves = surfaces.filter { isShelfIn(it, back, depth, bottom, top) }
            val shelfYs = shelves.map { it.center.y }
                .filter { it > bottom + 0.05f && it < top - 0.05f }
                .sorted()
                .fold(emptyList<Float>()) { acc, y -> if (acc.isNotEmpty() && y - acc.last() < 0.03f) acc else acc + MeshRefiner.cm(y) }
            sides.forEach { kindOverride[it.id] = SurfaceKind.NICHE_SIDE }
            headers.forEach { kindOverride[it.id] = SurfaceKind.NICHE_SIDE }
            // Boards at the very bottom or top are the recess floor and soffit, not shelves.
            shelves.forEach { b ->
                val edge = b.center.y <= bottom + 0.05f || b.center.y >= top - 0.05f
                kindOverride[b.id] = if (edge) SurfaceKind.NICHE_SIDE else SurfaceKind.SHELF
            }
            niches += Niche(
                id = "niche:${back.id}",
                backWallId = back.id,
                start = -back.width / 2f,
                end = back.width / 2f,
                depth = MeshRefiner.cm(depth),
                bottomY = MeshRefiner.cm(bottom),
                topY = MeshRefiner.cm(top),
                shelfYs = shelfYs,
                partIds = (sides + headers + shelves).map { it.id }.sorted(),
            )
        }
        val out = surfaces.map { s -> kindOverride[s.id]?.let { s.copy(kind = it) } ?: s }
        return Result(out, niches.sortedBy { it.id })
    }

    /** [s] is perpendicular to [back], about one niche-depth wide, at one end of [back], on the room side. */
    private fun isSideOf(s: Surface, back: Surface): Boolean {
        val a = back.along(s.center)
        val atEnd = abs(a + back.width / 2f) < END_TOL_M || abs(a - back.width / 2f) < END_TOL_M
        val d = back.distance(s.center)
        val depthOk = s.width in MIN_DEPTH_M..MAX_DEPTH_M && abs(d - s.width / 2f) < SIDE_DEPTH_TOL_M
        val heightOk = s.topY > back.bottomY + 0.3f && s.bottomY < back.topY - 0.3f
        return atEnd && depthOk && heightOk
    }

    /** [f] is parallel to [back], faces the same way and stands [depth] in front of it. */
    private fun isInFront(f: Surface, back: Surface, depth: Float): Boolean {
        if ((f.normal dot back.normal) < 0.95f) return false
        val d = back.distance(f.center)
        return d > MIN_DEPTH_M && abs(d - depth) < SIDE_DEPTH_TOL_M
    }

    /** [h] spans the recess opening above it. */
    private fun isHeaderOf(h: Surface, back: Surface): Boolean {
        val c = back.along(h.center)
        val s = max(c - h.width / 2f, -back.width / 2f); val e = min(c + h.width / 2f, back.width / 2f)
        return (e - s) > 0.7f * back.width && h.bottomY > back.bottomY + 0.5f && h.height < 1.2f
    }

    /** A horizontal board inside the recess volume, spanning at least half its width. */
    private fun isShelfIn(s: Surface, back: Surface, depth: Float, bottom: Float, top: Float): Boolean {
        if (abs(s.normal.y) < 0.9f) return false
        if (s.kind == SurfaceKind.FLOOR || s.kind == SurfaceKind.CEILING) return false
        val d = back.distance(s.center)
        if (d < -0.05f || d > depth + 0.05f) return false
        val a = back.along(s.center)
        if (a < -back.width / 2f - 0.05f || a > back.width / 2f + 0.05f) return false
        if (s.center.y < bottom - 0.05f || s.center.y > top + 0.05f) return false
        val span = abs(s.right dot back.right) * s.width + abs(s.up dot back.right) * s.height
        return span >= 0.5f * back.width
    }
}
