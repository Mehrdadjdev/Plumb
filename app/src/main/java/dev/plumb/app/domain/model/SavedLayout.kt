package dev.plumb.app.domain.model

import dev.plumb.app.domain.geom.Vec3

import dev.plumb.app.domain.room.ManualWall

import dev.plumb.app.domain.infra.ClearClaim
import dev.plumb.app.domain.infra.Fixture
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.infra.WallRect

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
    val fixtures: List<Fixture> = emptyList(),
    val claims: List<ClearClaim> = emptyList(),
    val nextFixtureNumber: Int = 1,
    val nextClaimNumber: Int = 1,
    val zoneRulesId: String? = null,
    val manualWalls: List<ManualWall> = emptyList(),
    val nextManualWallNumber: Int = 1,
) {
    val isEmpty: Boolean get() = !hasWork && manualWalls.isEmpty()
    /** Anything placed or marked on walls (hand-drawn walls alone are not work to restore onto). */
    val hasWork: Boolean get() = units.isNotEmpty() || services.isNotEmpty() || fixtures.isNotEmpty() || claims.isNotEmpty()

    /** Line-based text format (no JSON dependency, so it is unit-testable on the JVM). */
    fun encode(): String = buildString {
        appendLine("plumb-layout|1|$nextUnitNumber|$nextServiceNumber")
        units.forEach { appendLine("u|${it.id}|${it.itemId}|${it.wallId}|${it.offset}|${it.bottom}") }
        services.forEach { appendLine("s|${it.id}|${it.kind.name}|${it.wallId}|${it.a.offset}|${it.a.height}|${it.b.offset}|${it.b.height}") }
        fixtures.forEach { appendLine("f|${it.id}|${it.kind.name}|${it.wallId}|${it.point.offset}|${it.point.height}") }
        claims.forEach { c ->
            appendLine("c|${c.id}|${c.wallId}|${c.rect.start}|${c.rect.end}|${c.rect.bottom}|${c.rect.top}|${c.kinds.joinToString(",") { it.name }}")
        }
        appendLine("n|$nextFixtureNumber|$nextClaimNumber")
        zoneRulesId?.let { appendLine("r|$it") }
        manualWalls.forEach { appendLine("h|${it.id}|${it.a.x}|${it.a.y}|${it.a.z}|${it.b.x}|${it.b.y}|${it.b.z}|${it.height}") }
        if (manualWalls.isNotEmpty()) appendLine("hn|$nextManualWallNumber")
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
                val fixtures = mutableListOf<Fixture>()
                val claims = mutableListOf<ClearClaim>()
                var nextFixture = 1
                var nextClaim = 1
                var rules: String? = null
                val manual = mutableListOf<ManualWall>()
                var nextManual = 1
                lines.drop(1).map { it.split('|') }.forEach { f ->
                    when (f[0]) {
                        "u" -> units += SavedUnit(f[1], f[2], f[3], f[4].toFloat(), f[5].toFloat())
                        "s" -> services += HiddenService(
                            f[1], ServiceKind.valueOf(f[2]), f[3],
                            WallPoint(f[4].toFloat(), f[5].toFloat()), WallPoint(f[6].toFloat(), f[7].toFloat()),
                        )
                        "w" -> walls[f[1]] = WallSignature(f[2].toFloat(), f[3].toFloat())
                        // One unreadable fitting or note (e.g. a kind from a newer build) drops only that line.
                        "f" -> runCatching { Fixture(f[1], FixtureKind.valueOf(f[2]), f[3], WallPoint(f[4].toFloat(), f[5].toFloat())) }
                            .getOrNull()?.let { fixtures += it }
                        "c" -> runCatching {
                            ClearClaim(
                                f[1], f[2], WallRect(f[3].toFloat(), f[4].toFloat(), f[5].toFloat(), f[6].toFloat()),
                                f[7].split(',').filter { it.isNotBlank() }.map { ServiceKind.valueOf(it) }.toSet(),
                            )
                        }.getOrNull()?.let { claims += it }
                        "n" -> { nextFixture = f[1].toInt(); nextClaim = f[2].toInt() }
                        "r" -> rules = f[1]
                        "h" -> runCatching {
                            ManualWall(f[1], Vec3(f[2].toFloat(), f[3].toFloat(), f[4].toFloat()), Vec3(f[5].toFloat(), f[6].toFloat(), f[7].toFloat()), f[8].toFloat())
                        }.getOrNull()?.let { manual += it }
                        "hn" -> nextManual = f[1].toInt()
                    }
                }
                SavedLayout(units, services, head[2].toInt(), head[3].toInt(), walls, fixtures, claims, nextFixture, nextClaim, rules, manual, nextManual)
            }.getOrNull()
        }
    }
}
