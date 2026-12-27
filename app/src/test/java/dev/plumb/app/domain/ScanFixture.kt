package dev.plumb.app.domain

import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawMesh
import dev.plumb.app.domain.model.RawPlane

/**
 * Raw planes and wall/window/door meshes the PICO emulator apartment reported on 27 Dec 2026
 * (a temporary INFO dump of PlaneTrackingManager / MeshTrackingManager.loadAllAnchors()).
 */
object ScanFixture {
    data class Scan(val planes: List<RawPlane>, val meshes: List<RawMesh>)

    val apartment: Scan by lazy { load("/scan/emulator-apartment-20261227.txt") }

    fun text(path: String): String = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.bufferedReader().readText()

    private fun vec(s: String) = s.split(',').map { it.toFloat() }.let { Vec3(it[0], it[1], it[2]) }
    private fun quat(s: String) = s.split(',').map { it.toFloat() }.let { Quat(it[0], it[1], it[2], it[3]) }

    private fun load(path: String): Scan {
        val planes = ArrayList<RawPlane>()
        data class M(val id: String, val label: String, val pos: Vec3, val rot: Quat)
        val metas = LinkedHashMap<String, M>()
        val verts = HashMap<String, MutableList<Vec3>>()
        val idx = HashMap<String, MutableList<Int>>()
        val plane = Regex("""PLANE (\S+) (\S+) (\S+) pos=(\S+) rot=(\S+) bbox=\S+ v=(\S*) i=\S*""")
        val mesh = Regex("""MESH (\S+) pos=(\S+) rot=(\S+) .*\{(\w+)=.*""")
        text(path).lineSequence().forEach { line ->
            plane.matchEntire(line)?.destructured?.let { (id, sem, ori, pos, rot, v) ->
                val facing = when (ori) {
                    "VERTICAL" -> PlaneFacing.VERTICAL
                    "HORIZONTAL_UPWARD" -> PlaneFacing.HORIZONTAL_UP
                    "HORIZONTAL_DOWNWARD" -> PlaneFacing.HORIZONTAL_DOWN
                    else -> PlaneFacing.UNKNOWN
                }
                planes += RawPlane(id, sem, facing, vec(pos), quat(rot), v.split(';').filter { it.isNotBlank() }.map(::vec))
                return@forEach
            }
            mesh.matchEntire(line)?.destructured?.let { (id, pos, rot, label) ->
                metas[id.takeLast(4)] = M(id, label, vec(pos), quat(rot))
                return@forEach
            }
            val parts = line.split(' ', limit = 4)
            if (parts.size == 4 && parts[0] == "MV") verts.getOrPut(parts[1]) { mutableListOf() } += parts[3].split(';').map(::vec)
            if (parts.size == 4 && parts[0] == "MI") idx.getOrPut(parts[1]) { mutableListOf() } += parts[3].split(',').map { it.toInt() }
        }
        val meshes = metas.map { (k, m) -> RawMesh(m.id, m.label, m.pos, m.rot, verts[k].orEmpty(), idx[k].orEmpty()) }
        return Scan(planes, meshes)
    }

    fun id(suffix: String): String = apartment.planes.first { it.id.endsWith(suffix) }.id
}
