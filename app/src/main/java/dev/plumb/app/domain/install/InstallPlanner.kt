package dev.plumb.app.domain.install

import dev.plumb.app.domain.layout.Mount
import dev.plumb.app.domain.layout.PlacedUnit
import dev.plumb.app.domain.model.HiddenService
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.WallPoint
import kotlin.math.abs
import kotlin.math.roundToInt

/** A hole to drill: wall-frame offset (from wall center) and height above floor, meters. */
data class DrillPoint(
    val id: String,
    val unitId: String,
    val wallId: String,
    val offset: Float,
    val height: Float,
    /** Nearest hidden service within [InstallPlanner.SERVICE_CLEARANCE_M], if any. */
    val hazard: ServiceKind? = null,
    val hazardDistance: Float = 0f,
) {
    val unsafe: Boolean get() = hazard != null
}

/** A horizontal reference line to mark with a laser level. */
data class LevelLine(val id: String, val wallId: String, val height: Float, val start: Float, val end: Float) {
    val length: Float get() = end - start
}

/** One installer instruction and the markers it refers to. */
data class InstallStep(
    val index: Int,
    val title: String,
    val detail: String,
    val lineIds: List<String> = emptyList(),
    val drillIds: List<String> = emptyList(),
    val unitIds: List<String> = emptyList(),
)

data class InstallPlan(val lines: List<LevelLine>, val drills: List<DrillPoint>, val steps: List<InstallStep>) {
    companion object {
        val EMPTY = InstallPlan(emptyList(), emptyList(), emptyList())
    }
}

/**
 * Turns a layout into installer markers and ordered steps. Fixing points are generic
 * guidance (inset 5 cm from carcass sides, 5 cm below the top); real projects follow
 * the manufacturer's sheet.
 */
object InstallPlanner {
    const val SIDE_INSET_M = 0.05f
    const val TOP_INSET_M = 0.05f
    const val SHELF_END_INSET_M = 0.10f
    const val LINE_OVERHANG_M = 0.05f
    const val DRILL_DIAMETER_MM = 8
    /** Keep fixing holes at least this far from a traced pipe or cable. */
    const val SERVICE_CLEARANCE_M = 0.10f

    fun plan(units: List<PlacedUnit>, services: List<HiddenService> = emptyList()): InstallPlan {
        if (units.isEmpty()) return InstallPlan.EMPTY
        val drills = units.flatMap { drillsFor(it) }.map { withHazard(it, services) }
        val lines = linesFor(units, drills)
        val steps = mutableListOf<InstallStep>()
        lines.forEach { l ->
            steps += InstallStep(
                steps.size, "Mark level line at ${cm(l.height)} cm",
                "Laser or spirit level, ${cm(l.length)} cm long. Check for pipes and cables first.",
                lineIds = listOf(l.id),
            )
        }
        units.sortedBy { it.offset }.forEach { u ->
            val holes = drills.filter { it.unitId == u.id }
            if (holes.isNotEmpty()) {
                val risky = holes.filter { it.unsafe }.minByOrNull { it.hazardDistance }
                val fix = "Plug, then fix the ${if (u.item.mount == Mount.FLOOR) "anti-tip bracket" else "hanging rail"}."
                steps += InstallStep(
                    steps.size,
                    (if (risky != null) "⚠ " else "") + "Drill ${holes.size} × Ø$DRILL_DIAMETER_MM mm for ${u.item.name}",
                    if (risky != null) {
                        run {
                            val what = risky.hazard!!.label.lowercase()
                            val where = if (cm(risky.hazardDistance) < 2) "right on the $what" else "${cm(risky.hazardDistance)} cm from the $what"
                            "A hole is $where (amber frame). Move the unit or confirm with a detector before drilling. $fix"
                        }
                    } else "Red markers. $fix",
                    drillIds = holes.map { it.id },
                )
            }
        }
        units.sortedWith(compareBy({ it.item.mount != Mount.FLOOR }, { it.offset })).forEach { u ->
            val verb = if (u.item.mount == Mount.FLOOR) "Set and level" else "Hang"
            steps += InstallStep(
                steps.size, "$verb ${u.item.name}",
                "Bottom at ${cm(u.bottom)} cm above the floor. Check gaps and level.",
                unitIds = listOf(u.id),
            )
        }
        steps += InstallStep(steps.size, "Final check", "Doors aligned, ${units.size} units level and fixed.", unitIds = units.map { it.id })
        return InstallPlan(lines, drills, steps)
    }

    internal fun drillsFor(u: PlacedUnit): List<DrillPoint> {
        val offsets: List<Float>
        val height: Float
        if (u.item.mount == Mount.FREE) {
            val inset = SHELF_END_INSET_M.coerceAtMost(u.item.width / 4f)
            val ends = listOf(u.left + inset, u.right - inset)
            offsets = if (u.item.width > 1.0f) listOf(ends[0], u.offset, ends[1]) else ends
            height = u.bottom + u.item.height / 2f
        } else {
            offsets = listOf(u.left + SIDE_INSET_M, u.right - SIDE_INSET_M)
            height = u.top - TOP_INSET_M
        }
        return offsets.mapIndexed { i, o -> DrillPoint("${u.id}-d$i", u.id, u.wallId, o, height) }
    }

    internal fun withHazard(d: DrillPoint, services: List<HiddenService>): DrillPoint {
        val p = WallPoint(d.offset, d.height)
        val nearest = services.filter { it.wallId == d.wallId }.minByOrNull { it.distanceTo(p) } ?: return d
        val dist = nearest.distanceTo(p)
        return if (dist < SERVICE_CLEARANCE_M) d.copy(hazard = nearest.kind, hazardDistance = dist) else d
    }

    /** One line per wall and fixing height (within 1 cm), spanning its drill points. */
    internal fun linesFor(units: List<PlacedUnit>, drills: List<DrillPoint>): List<LevelLine> {
        val groups = mutableListOf<MutableList<DrillPoint>>()
        drills.sortedWith(compareBy({ it.wallId }, { it.height })).forEach { d ->
            val g = groups.lastOrNull()
            if (g != null && g.first().wallId == d.wallId && abs(g.first().height - d.height) <= 0.01f) g += d else groups += mutableListOf(d)
        }
        return groups.mapIndexed { i, g ->
            val owners = units.filter { u -> g.any { it.unitId == u.id } }
            LevelLine(
                "line$i", g.first().wallId, g.first().height,
                owners.minOf { it.left } - LINE_OVERHANG_M, owners.maxOf { it.right } + LINE_OVERHANG_M,
            )
        }
    }

    fun cm(m: Float): Int = (m * 100f).roundToInt()
}
