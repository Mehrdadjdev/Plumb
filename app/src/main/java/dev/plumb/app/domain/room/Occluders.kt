package dev.plumb.app.domain.room

/**
 * Picks the parts of the environment mesh that should hide virtual content: real furniture and
 * objects. Structural surfaces (walls, floor, ceiling, doors, windows) are left out: the room
 * overlay and the install markers are drawn on them, and the mesh's few centimetres of noise
 * would cut holes in those overlays.
 */
object Occluders {
    val LABELS: Set<String> = setOf(
        "TABLE", "SOFA", "CHAIR", "CABINET", "BED", "PLANT", "SCREEN", "REFRIGERATOR",
        "WASHING_MACHINE", "AIR_CONDITIONER", "LAMP", "COLUMN", "BEAM", "STAIRWAY", "HUMAN",
    )

    /**
     * The triangles of [indices] whose three vertices all carry an occluding label.
     * [labels] is the per-vertex semantic list of the mesh anchor.
     */
    fun triangles(indices: List<Int>, labels: List<String>, keep: Set<String> = LABELS): List<Int> {
        val out = ArrayList<Int>(indices.size)
        var i = 0
        while (i + 2 < indices.size) {
            val a = indices[i]; val b = indices[i + 1]; val c = indices[i + 2]
            if (labels.getOrNull(a) in keep && labels.getOrNull(b) in keep && labels.getOrNull(c) in keep) {
                out += a; out += b; out += c
            }
            i += 3
        }
        return out
    }

    /** Drops vertices no kept triangle uses and renumbers the indices. Returns null when empty. */
    fun <V> compact(vertices: List<V>, indices: List<Int>): Pair<List<V>, List<Int>>? {
        if (indices.isEmpty()) return null
        val remap = HashMap<Int, Int>()
        val kept = ArrayList<V>()
        val out = indices.map { old -> remap.getOrPut(old) { kept.add(vertices[old]); kept.size - 1 } }
        return kept to out
    }
}
