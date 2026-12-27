package dev.plumb.app.domain.model

/** A placed unit as stored between sessions: catalog id instead of the full item. */
data class SavedUnit(val id: String, val itemId: String, val wallId: String, val offset: Float, val bottom: Float)

/**
 * Size of a wall that saved items refer to. Plane ids change when tracking re-localises; the
 * size lets the items find the same wall again.
 */
data class WallSignature(val width: Float, val height: Float) {
    fun matches(s: Surface): Boolean = kotlin.math.abs(s.width - width) < TOLERANCE_M && kotlin.math.abs(s.height - height) < TOLERANCE_M

    companion object {
        const val TOLERANCE_M = 0.06f
        fun of(s: Surface) = WallSignature(s.width, s.height)
    }
}

/** Everything needed to restore a layout on the same room. */
data class SavedLayout(
    val units: List<SavedUnit>,
    val services: List<HiddenService>,
    val nextUnitNumber: Int,
    val nextServiceNumber: Int,
    val walls: Map<String, WallSignature> = emptyMap(),
) {
    val isEmpty: Boolean get() = units.isEmpty() && services.isEmpty()

    /** Line-based text format (no JSON dependency, so it is unit-testable on the JVM). */
    fun encode(): String = buildString {
        appendLine("plumb-layout|1|$nextUnitNumber|$nextServiceNumber")
        units.forEach { appendLine("u|${it.id}|${it.itemId}|${it.wallId}|${it.offset}|${it.bottom}") }
        services.forEach { appendLine("s|${it.id}|${it.kind.name}|${it.wallId}|${it.a.offset}|${it.a.height}|${it.b.offset}|${it.b.height}") }
        walls.toSortedMap().forEach { (id, sig) -> appendLine("w|$id|${sig.width}|${sig.height}") }
    }

    companion object {
        /** Parses [text]; returns null for anything unrecognised rather than throwing. */
        fun decode(text: String?): SavedLayout? {
            val lines = text?.lines()?.filter { it.isNotBlank() } ?: return null
            val head = lines.firstOrNull()?.split('|') ?: return null
            if (head.size < 4 || head[0] != "plumb-layout" || head[1] != "1") return null
            return runCatching {
                val units = mutableListOf<SavedUnit>()
                val services = mutableListOf<HiddenService>()
                val walls = linkedMapOf<String, WallSignature>()
                lines.drop(1).map { it.split('|') }.forEach { f ->
                    when (f[0]) {
                        "u" -> units += SavedUnit(f[1], f[2], f[3], f[4].toFloat(), f[5].toFloat())
                        "s" -> services += HiddenService(
                            f[1], ServiceKind.valueOf(f[2]), f[3],
                            WallPoint(f[4].toFloat(), f[5].toFloat()), WallPoint(f[6].toFloat(), f[7].toFloat()),
                        )
                        "w" -> walls[f[1]] = WallSignature(f[2].toFloat(), f[3].toFloat())
                    }
                }
                SavedLayout(units, services, head[2].toInt(), head[3].toInt(), walls)
            }.getOrNull()
        }
    }
}
