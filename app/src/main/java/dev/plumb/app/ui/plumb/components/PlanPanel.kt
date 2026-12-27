package dev.plumb.app.ui.plumb.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.plumb.app.domain.model.SurfaceKind
import kotlin.math.abs
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.Material
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.install.InstallPlanner.cm
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.ui.plumb.PlumbUiState

internal val PLAN_PANEL_WIDTH = 520.dp
internal val PLAN_PANEL_HEIGHT = 760.dp

/** Plan colours come from PicoTheme semantic roles so the plan matches the system palette. */
private data class PlanColors(val wall: Color, val selected: Color, val opening: Color, val unit: Color, val conflict: Color, val shelf: Color)

/** Second window: live top-down plan of the scanned room plus the bill of materials. Stateless. */
@Composable
internal fun PlanPanel(state: PlumbUiState) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    Column(
        modifier = Modifier.size(PLAN_PANEL_WIDTH, PLAN_PANEL_HEIGHT)
            .clip(RoundedCornerShape(32.dp))
            .backgroundMaterial(enable = true, style = Material.Regular)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Floor plan", style = type.titleLarge, color = colors.labelPrimary)
        Text(planLegend(state), style = type.bodySmall, color = colors.labelSecondary)
        val pc = PlanColors(colors.labelTertiary, colors.interaction, colors.alert, colors.passable, colors.error, colors.labelSecondary)
        Canvas(Modifier.fillMaxWidth().height(330.dp)) { drawPlan(state, pc) }
        Text("Bill of materials", style = type.titleMedium, color = colors.labelPrimary)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.bom.isEmpty()) {
                Text("Nothing placed yet.", style = type.bodyMedium, color = colors.labelSecondary)
            }
            state.bom.forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${line.count} × ${line.item.name}", style = type.bodyMedium, color = colors.labelPrimary)
                    Text("€${line.totalEur}", style = type.bodyMedium, color = colors.labelPrimary)
                }
            }
        }
        val run = state.units.sumOf { it.item.width.toDouble() }.toFloat()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${state.units.size} units · ${cm(run)} cm run · ${state.plan.drills.size} holes", style = type.bodyMedium, color = colors.labelSecondary)
            Text("€${state.totalEur}", style = type.titleMedium, color = colors.labelPrimary)
        }
        Text("Prices are illustrative.", style = type.bodyTiny, color = colors.labelTertiary)
    }
}

private fun planLegend(state: PlumbUiState): String {
    val r = state.room
    val extras = listOfNotNull(
        r.curves.size.takeIf { it > 0 }?.let { "$it curved" },
        r.niches.size.takeIf { it > 0 }?.let { n -> "$n niche${if (n > 1) "s" else ""}" + r.niches.sumOf { it.shelfYs.size }.let { if (it > 0) " ($it shelves)" else "" } },
        r.walls.count { it.id.startsWith("glass-wall:") }.takeIf { it > 0 }?.let { "$it glass" },
    )
    val base = "Blue = selected wall · orange = windows and doors, kept clear"
    return if (extras.isEmpty()) base else "$base · ${extras.joinToString(" · ")}"
}

private fun DrawScope.drawPlan(state: PlumbUiState, pc: PlanColors) {
    val room = state.room
    val walls = room.walls
    if (walls.isEmpty()) return
    val sides = room.surfaces.filter { it.kind == SurfaceKind.NICHE_SIDE && abs(it.normal.y) < 0.5f }
    val pts = walls.flatMap { listOf(it.leftEnd(), it.rightEnd()) } + room.curves.flatMap { it.points }
    val minX = pts.minOf { it.x }; val maxX = pts.maxOf { it.x }
    val minZ = pts.minOf { it.z }; val maxZ = pts.maxOf { it.z }
    val spanX = (maxX - minX).coerceAtLeast(0.5f); val spanZ = (maxZ - minZ).coerceAtLeast(0.5f)
    val scale = minOf(size.width / spanX, size.height / spanZ) * 0.9f
    val ox = (size.width - spanX * scale) / 2f; val oz = (size.height - spanZ * scale) / 2f
    fun map(v: Vec3) = Offset(ox + (v.x - minX) * scale, oz + (v.z - minZ) * scale)

    walls.forEach { w ->
        val c = if (w.id == state.selectedWallId) pc.selected else pc.wall
        drawLine(c, map(w.leftEnd()), map(w.rightEnd()), strokeWidth = if (w.id == state.selectedWallId) 9f else 5f, cap = StrokeCap.Round)
    }
    sides.forEach { sd ->
        val a = sd.center - sd.right * (sd.width / 2f); val b = sd.center + sd.right * (sd.width / 2f)
        drawLine(pc.wall, map(a), map(b), strokeWidth = 3f, cap = StrokeCap.Round)
    }
    room.curves.forEach { c ->
        val path = Path().apply {
            val first = map(c.points.first())
            moveTo(first.x, first.y)
            c.points.drop(1).forEach { p -> map(p).let { lineTo(it.x, it.y) } }
        }
        drawPath(path, pc.wall, style = Stroke(width = 5f, cap = StrokeCap.Round))
    }
    room.shelves.forEach { sh ->
        // A shelf board seen from above: its long edge, drawn thin inside the recess.
        val along = if (sh.width >= sh.height) sh.right * (sh.width / 2f) else sh.up * (sh.height / 2f)
        drawLine(pc.shelf, map(sh.center - along), map(sh.center + along), strokeWidth = 3f, cap = StrokeCap.Round)
    }
    room.openings.forEach { o ->
        drawLine(pc.opening, map(o.leftEnd()), map(o.rightEnd()), strokeWidth = 9f, cap = StrokeCap.Round)
    }
    val conflicted = state.conflicts.map { it.unitId }.toSet()
    state.units.forEach { u ->
        val wall = room.surface(u.wallId) ?: return@forEach
        val pose = LayoutEngine.pose(u, wall, room.floorY)
        val hw = u.item.width / 2f; val hd = u.item.depth / 2f
        val corners = listOf(
            pose.center - wall.right * hw - wall.normal * hd,
            pose.center + wall.right * hw - wall.normal * hd,
            pose.center + wall.right * hw + wall.normal * hd,
            pose.center - wall.right * hw + wall.normal * hd,
        ).map(::map)
        val path = Path().apply {
            moveTo(corners[0].x, corners[0].y)
            corners.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        val color = when {
            u.id in conflicted -> pc.conflict
            u.id == state.selectedUnitId -> pc.selected
            else -> pc.unit
        }
        drawPath(path, color)
    }
}
