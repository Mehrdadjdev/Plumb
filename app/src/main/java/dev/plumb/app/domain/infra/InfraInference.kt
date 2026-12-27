package dev.plumb.app.domain.infra

import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.WallPoint

/** What the inference needs to know about one wall, in wall coordinates. */
data class WallInfo(
    val id: String,
    /** Along-wall extent from the centre: start, end. */
    val start: Float,
    val end: Float,
    /** Floor to ceiling, meters. */
    val height: Float,
    /** Doors and windows on this wall: no cable or pipe is drawn through them. */
    val openings: List<WallRect> = emptyList(),
)

/**
 * Guesses where pipes and cables run from the fittings the user showed, using installation-zone
 * rules ([ZoneRules]). The output is a set of probability bands, never lines: the exact route is
 * unknown. A wall with no fittings gets no bands, and that must not read as "nothing there".
 */
object InfraInference {
    /** Confidence of each rule. Relative ordering only; not a measured probability. */
    object Weight {
        const val FUSE_BOX = 0.8f
        const val ABOVE_SWITCH = 0.7f
        const val ABOVE_SOCKET = 0.55f
        const val BELOW_SOCKET = 0.45f
        const val CEILING_BAND = 0.5f
        const val MIDDLE_BAND = 0.45f
        const val FLOOR_BAND = 0.35f
        const val SOCKET_LINE = 0.4f
        const val BELOW_SWITCH = 0.35f
        const val EDGE_BAND = 0.2f
        const val BELOW_WATER = 0.5f
        const val ABOVE_SHOWER = 0.4f
        const val PIPE_FLOOR_BAND = 0.3f
    }

    fun infer(
        walls: List<WallInfo>,
        fixtures: List<Fixture>,
        claims: List<ClearClaim> = emptyList(),
        rules: ZoneRules = ZoneRules.DIN_18015_3,
    ): List<InferredZone> = walls.flatMap { wall ->
        val here = fixtures.filter { it.wallId == wall.id }
        val raw = power(wall, here.filter { it.kind.service == ServiceKind.POWER }, rules) +
            water(wall, here.filter { it.kind.service == ServiceKind.WATER }, rules)
        val wallRect = WallRect(wall.start, wall.end, 0f, wall.height)
        val cuts = claims.filter { it.wallId == wall.id }
        var n = 0
        raw.flatMap { z ->
            val clipped = z.rect.intersect(wallRect) ?: return@flatMap emptyList()
            var parts = listOf(clipped)
            wall.openings.forEach { o -> parts = parts.flatMap { it.minus(o) } }
            cuts.filter { z.kind in it.kinds }.forEach { c -> parts = parts.flatMap { it.minus(c.rect) } }
            parts.map { z.copy(rect = it) }
        }.map { it.copy(id = "Z-${it.kind.name.first()}-${wall.id.takeLast(6)}-${n++}") }
    }

    private fun power(wall: WallInfo, fixtures: List<Fixture>, r: ZoneRules): List<InferredZone> {
        if (fixtures.isEmpty()) return emptyList()
        val h = wall.height
        val out = ArrayList<InferredZone>()
        fun zone(rect: WallRect, c: Float, why: String) { out += InferredZone("", ServiceKind.POWER, wall.id, rect, c, why) }
        val top = WallRect(wall.start, wall.end, h - r.ceilingBand.endInclusive, h - r.ceilingBand.start)
        zone(top, Weight.CEILING_BAND, "cables run along the zone below the ceiling (${r.label})")
        fixtures.forEach { f ->
            val p = f.point
            val strip = { bottom: Float, topY: Float -> WallRect(p.offset - r.accessoryHalfWidth, p.offset + r.accessoryHalfWidth, bottom, topY) }
            when (f.kind) {
                FixtureKind.CONSUMER_UNIT -> zone(strip(0f, h), Weight.FUSE_BOX, "every circuit leaves the fuse box vertically")
                FixtureKind.SWITCH, FixtureKind.WALL_LIGHT -> {
                    zone(strip(p.height, h), Weight.ABOVE_SWITCH, "the ${f.kind.label.lowercase()} is fed from above")
                    if (r.inLineWithAccessory) zone(strip(0f, p.height), Weight.BELOW_SWITCH, "or from below, in line with it (${r.label})")
                }
                FixtureKind.SOCKET -> {
                    zone(strip(p.height, h), Weight.ABOVE_SOCKET, "the socket may be fed from above")
                    zone(strip(0f, p.height), Weight.BELOW_SOCKET, "or from below")
                }
                else -> Unit
            }
            if (f.kind.service == ServiceKind.POWER && r.inLineWithAccessory) {
                zone(
                    WallRect(wall.start, wall.end, p.height - r.accessoryHalfWidth, p.height + r.accessoryHalfWidth),
                    Weight.SOCKET_LINE, "cables may run level with the ${f.kind.label.lowercase()} (${r.label})",
                )
            }
        }
        val sockets = fixtures.filter { it.kind == FixtureKind.SOCKET }
        r.floorBand?.takeIf { sockets.isNotEmpty() }?.let { b ->
            zone(WallRect(wall.start, wall.end, b.start, b.endInclusive), Weight.FLOOR_BAND, "socket circuits often run in the zone above the floor (${r.label})")
        }
        r.middleBand?.takeIf { b -> sockets.any { it.point.height in b } }?.let { b ->
            zone(WallRect(wall.start, wall.end, b.start, b.endInclusive), Weight.MIDDLE_BAND, "worktop sockets are linked in the middle zone (${r.label})")
        }
        edges(wall).forEach { (edge, inward) ->
            val a = edge + inward * r.edgeBand.start
            val b = edge + inward * r.edgeBand.endInclusive
            zone(WallRect(minOf(a, b), maxOf(a, b), 0f, h), Weight.EDGE_BAND, "vertical zone beside a corner or opening (${r.label})")
        }
        return out
    }

    private fun water(wall: WallInfo, fixtures: List<Fixture>, r: ZoneRules): List<InferredZone> {
        if (fixtures.isEmpty()) return emptyList()
        val out = ArrayList<InferredZone>()
        fun zone(rect: WallRect, c: Float, why: String) { out += InferredZone("", ServiceKind.WATER, wall.id, rect, c, why) }
        fixtures.forEach { f ->
            val p = f.point
            val strip = { bottom: Float, top: Float -> WallRect(p.offset - r.pipeHalfWidth, p.offset + r.pipeHalfWidth, bottom, top) }
            if (r.pipeBelowFixture) zone(strip(0f, p.height + 0.05f), Weight.BELOW_WATER, "supply and drain usually drop below the ${f.kind.label.lowercase()} (common practice, no standard)")
            if (f.kind == FixtureKind.SHOWER) zone(strip(p.height, 2.2f), Weight.ABOVE_SHOWER, "a shower riser may run up to the head")
        }
        zone(WallRect(wall.start, wall.end, r.pipeFloorBand.start, r.pipeFloorBand.endInclusive), Weight.PIPE_FLOOR_BAND, "pipes are often run low along the wall (common practice)")
        return out
    }

    /** Wall ends and opening sides, each with the direction that points away from the edge. */
    private fun edges(wall: WallInfo): List<Pair<Float, Float>> =
        listOf(wall.start to 1f, wall.end to -1f) + wall.openings.flatMap { listOf(it.start to -1f, it.end to 1f) }

    /** The most likely guessed zone within [margin] of [p], if any. */
    fun strongestAt(zones: List<InferredZone>, wallId: String, p: WallPoint, margin: Float): InferredZone? =
        zones.filter { it.wallId == wallId && it.rect.contains(p, margin) }.maxByOrNull { it.confidence }
}
