package dev.plumb.app.domain.infra

/**
 * Where electricians are told to run concealed cables, as bands on a wall. Values are data, not
 * code, so another country's rules are a new preset. Heights are above the finished floor or
 * below the ceiling, meters; widths are the band's own extent.
 *
 * Sources (secondary summaries; check the current edition of the standard before relying on it):
 * - DIN 18015-3 (Germany, widely followed in central Europe): horizontal zones 15–45 cm below the
 *   ceiling and 15–45 cm above the floor, a middle zone 100–130 cm where work surfaces are
 *   expected, vertical zones 10–30 cm beside doors, windows and corners.
 *   baunetzwissen.de "Leitungsverlegung und Installationszonen"; jung-group.com "Installation zones".
 * - BS 7671 regulation 522.6.202 (UK): within 150 mm of the top of the wall or of a corner, and
 *   horizontally or vertically in line with the accessory the cable serves.
 *   electrical.theiet.org Wiring Matters 2015; NICEIC "Cables concealed".
 *
 * Water and heating pipes have no comparable zone standard. [pipeBelowFixture] and
 * [pipeFloorBand] encode common practice only and are given lower confidence.
 */
data class ZoneRules(
    val id: String,
    val label: String,
    /** Horizontal band measured down from the ceiling: from, to. */
    val ceilingBand: ClosedFloatingPointRange<Float>,
    /** Horizontal band measured up from the floor, or null when the rules have none. */
    val floorBand: ClosedFloatingPointRange<Float>?,
    /** Middle horizontal band (heights above the floor), used when a fitting sits inside it. */
    val middleBand: ClosedFloatingPointRange<Float>?,
    /** Vertical band beside corners and openings, measured from the edge: from, to. */
    val edgeBand: ClosedFloatingPointRange<Float>,
    /** Half width of the vertical band straight above and below a fitting. */
    val accessoryHalfWidth: Float,
    /** Half width of a supply or drain pipe band below a water fitting. */
    val pipeHalfWidth: Float = 0.10f,
    /** Band above the floor where pipes are commonly run to a fitting. */
    val pipeFloorBand: ClosedFloatingPointRange<Float> = 0.0f..0.40f,
    /** Pipes usually drop straight below a water fitting. */
    val pipeBelowFixture: Boolean = true,
    /** Cables may run horizontally or vertically in line with any accessory (BS 7671 522.6.202). */
    val inLineWithAccessory: Boolean = false,
) {
    companion object {
        val DIN_18015_3 = ZoneRules(
            id = "din18015-3", label = "DIN 18015-3 (EU practice)",
            ceilingBand = 0.15f..0.45f, floorBand = 0.15f..0.45f, middleBand = 1.00f..1.30f,
            edgeBand = 0.10f..0.30f, accessoryHalfWidth = 0.10f,
        )
        val BS_7671 = ZoneRules(
            id = "bs7671", label = "BS 7671 (UK)",
            ceilingBand = 0.0f..0.15f, floorBand = null, middleBand = null,
            edgeBand = 0.0f..0.15f, accessoryHalfWidth = 0.075f, inLineWithAccessory = true,
        )
        val ALL = listOf(DIN_18015_3, BS_7671)
        fun byId(id: String?) = ALL.firstOrNull { it.id == id } ?: DIN_18015_3
    }
}
