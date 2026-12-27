package dev.plumb.app.ui.plumb.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.Material

internal val RECALL_CHIP_WIDTH = 320.dp
internal val RECALL_CHIP_HEIGHT = 96.dp

/** Small head-locked chip shown when pinned panels are out of view. Stateless. */
@Composable
internal fun RecallChip(onClick: () -> Unit) {
    Box(
        Modifier.size(RECALL_CHIP_WIDTH, RECALL_CHIP_HEIGHT)
            .clip(RoundedCornerShape(48.dp))
            .backgroundMaterial(enable = true, style = Material.Regular),
        contentAlignment = Alignment.Center,
    ) {
        Button(onClick = onClick, size = ButtonDefaults.Regular) { Text("Bring panels here") }
    }
}
