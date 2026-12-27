package dev.plumb.app.domain.layout

import dev.plumb.app.domain.install.InstallPlanner
import dev.plumb.app.domain.model.HiddenService
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.Surface

/**
 * Fills a wall with a base-cabinet row and a wall-cabinet row, widest units first.
 * Every candidate goes through the same checks as a hand-placed unit (openings, overlaps,
 * the wall's ends, detected furniture) plus the drilling clearance from traced services,
 * so the result is clean by construction.
 */
object AutoFill {
    private const val STEP_M = 0.05f
    private const val BASE_MAX_HEIGHT_M = 1.0f

    /** Wall-row height shifts tried in order (smallest change first, lowering preferred). */
    private val WALL_ROW_SHIFTS_M = listOf(0f, -0.05f, -0.10f, -0.15f, -0.20f, 0.05f, 0.10f)

    data class Result(
        val units: List<PlacedUnit>,
        val baseCount: Int,
        val wallCount: Int,
        val nextNumber: Int,
        /** How far the wall row moved from its standard height to clear services or obstacles. */
        val wallRowShiftM: Float = 0f,
    )

    fun fill(
        wall: Surface,
        room: RoomModel,
        existing: List<PlacedUnit>,
        services: List<HiddenService>,
        catalog: List<CatalogItem>,
        firstNumber: Int,
    ): Result {
        val base = catalog.filter { it.mount == Mount.FLOOR && it.height < BASE_MAX_HEIGHT_M }.sortedByDescending { it.width }
        val wallItems = catalog.filter { it.mount == Mount.WALL }.sortedByDescending { it.width }
        val baseRow = fillRow(base, 0f, wall, room, existing, services, firstNumber)
        // Pick the wall-row height that fits the most run; the earliest shift wins a tie.
        var best = fillRow(wallItems, 0f, wall, room, existing + baseRow, services, firstNumber + baseRow.size)
        var bestShift = 0f
        for (shift in WALL_ROW_SHIFTS_M.drop(1)) {
            val row = fillRow(wallItems, shift, wall, room, existing + baseRow, services, firstNumber + baseRow.size)
            if (run(row) > run(best) + 0.001f) { best = row; bestShift = shift }
        }
        if (best.isEmpty()) bestShift = 0f
        val all = baseRow + best
        return Result(all, baseRow.size, best.size, firstNumber + all.size, bestShift)
    }

    private fun run(units: List<PlacedUnit>) = units.sumOf { it.item.width.toDouble() }.toFloat()

    private fun fillRow(
        items: List<CatalogItem>,
        shift: Float,
        wall: Surface,
        room: RoomModel,
        existing: List<PlacedUnit>,
        services: List<HiddenService>,
        firstNumber: Int,
    ): List<PlacedUnit> {
        if (items.isEmpty()) return emptyList()
        val placed = mutableListOf<PlacedUnit>()
        var number = firstNumber
        val narrowest = items.minOf { it.width }
        var x = -wall.width / 2f
        while (x + narrowest <= wall.width / 2f + 0.001f) {
            val fit = items.firstNotNullOfOrNull { item ->
                val u = PlacedUnit("U$number", item, wall.id, LayoutEngine.snap(x + item.width / 2f), item.defaultBottomM + shift)
                u.takeIf { ok(it, wall, room, existing + placed, services) }
            }
            if (fit != null) {
                placed += fit
                number++
                x = fit.right
            } else {
                x += STEP_M
            }
        }
        return placed
    }

    private fun ok(u: PlacedUnit, wall: Surface, room: RoomModel, others: List<PlacedUnit>, services: List<HiddenService>): Boolean {
        if (u.left < -wall.width / 2f - 0.001f || u.right > wall.width / 2f + 0.001f) return false
        if (LayoutEngine.conflicts(others + u, room).any { it.unitId == u.id }) return false
        return InstallPlanner.drillsFor(u).none { InstallPlanner.withHazard(it, services).unsafe }
    }
}
