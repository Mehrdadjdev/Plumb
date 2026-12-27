package dev.plumb.app.ui.plumb.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.Material
import dev.plumb.app.domain.install.InstallPlanner.cm
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.ui.plumb.PlumbUiState

internal val LABEL_WIDTH = 380.dp
internal val LABEL_HEIGHT = 112.dp

/** Small world-anchored tag above the selected unit with its key dimensions. Stateless. */
@Composable
internal fun DimensionLabel(state: PlumbUiState) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    val u = state.selectedUnit
    val wall = u?.let { state.room.surface(it.wallId) }
    Column(
        Modifier.size(LABEL_WIDTH, LABEL_HEIGHT).clip(RoundedCornerShape(20.dp))
            .backgroundMaterial(enable = true, style = Material.Thick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (u != null && wall != null) {
            Text(u.item.name, style = type.labelMedium, color = colors.labelSecondary)
            Text(
                "${cm(LayoutEngine.fromLeftEnd(u, wall))} cm from left · ${cm(u.bottom)} cm up",
                style = type.titleMedium, color = colors.labelPrimary,
            )
        }
    }
}
