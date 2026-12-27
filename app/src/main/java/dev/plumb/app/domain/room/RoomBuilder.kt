package dev.plumb.app.domain.room

import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.RawMesh
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.SurfaceKind
import kotlin.math.abs

/**
 * Builds the room from planes (primary) and the environment mesh (refinement):
 * glass walls → interior-facing frames → recesses and shelves → mesh trims → curved runs.
 */
object RoomBuilder {
    fun build(raw: List<RawPlane>, meshes: List<RawMesh> = emptyList(), viewers: List<Vec3> = emptyList()): RoomModel {
        val framed = raw.mapNotNull { SurfaceFactory.frame(it) }
        val floorY = framed.filter { it.kind == SurfaceKind.FLOOR }.minOfOrNull { it.center.y }
            ?: framed.filter { it.kind == SurfaceKind.WALL }.minOfOrNull { it.bottomY } ?: 0f
        val ceilingY = framed.filter { it.kind == SurfaceKind.CEILING && abs(it.normal.y) > 0.5f }.maxOfOrNull { it.center.y }
            ?: framed.filter { it.kind == SurfaceKind.WALL }.maxOfOrNull { it.topY } ?: (floorY + 2.5f)
        val facets = MeshRefiner.facets(meshes, setOf("WALL"))
        val glass = MeshRefiner.glassWalls(framed.filter { it.kind != SurfaceKind.OTHER }, raw, meshes, facets, floorY, ceilingY)
        val all = framed + glass
        val interior = SurfaceFactory.interiorReference(all)
        val faced = if (viewers.isNotEmpty()) SurfaceFactory.orient(all, viewers, interior)
        else all.map { s -> if (s.kind.isVerticalFace() && abs(s.normal.y) < 0.5f) SurfaceFactory.faceToward(s, interior) else s }
        val grouped = NicheFinder.find(faced)
        val trimmed = MeshRefiner.trimWalls(grouped.surfaces, facets)
        val curves = MeshRefiner.curves(trimmed, facets)
        val kept = trimmed.filter { SurfaceFactory.keep(it) }.sortedBy { it.id }
        return RoomModel(kept, curves, grouped.niches)
    }

    private fun SurfaceKind.isVerticalFace() =
        this == SurfaceKind.WALL || this == SurfaceKind.DOOR || this == SurfaceKind.WINDOW || this == SurfaceKind.NICHE_SIDE
}
