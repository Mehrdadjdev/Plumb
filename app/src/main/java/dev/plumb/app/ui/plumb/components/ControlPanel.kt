package dev.plumb.app.ui.plumb.components

import androidx.compose.runtime.remember

import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.setValue

import androidx.compose.runtime.getValue

import dev.plumb.app.domain.room.ManualWall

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.ToggleButton
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.Material
import dev.plumb.app.data.room.ScanStatus
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.infra.ZoneRules
import dev.plumb.app.domain.install.InstallPlanner.cm
import dev.plumb.app.platform.voice.VoiceStatus
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.ui.plumb.Mode
import dev.plumb.app.ui.plumb.PlumbEvent
import dev.plumb.app.ui.plumb.PlumbUiState

internal val CONTROL_PANEL_WIDTH = 600.dp
internal val CONTROL_PANEL_HEIGHT = 900.dp

/** Main window: mode switcher and the tools for the current mode. Stateless. */
@Composable
internal fun ControlPanel(
    state: PlumbUiState,
    onEvent: (PlumbEvent) -> Unit,
    onRequestPermission: () -> Unit,
    voice: VoiceStatus = VoiceStatus.UNAVAILABLE,
    voiceNotice: String? = null,
    onTalk: () -> Unit = {},
    onRoomSetup: () -> Boolean = { false },
) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    Column(
        modifier = Modifier.size(CONTROL_PANEL_WIDTH, CONTROL_PANEL_HEIGHT)
            .clip(RoundedCornerShape(32.dp))
            .backgroundMaterial(enable = true, style = Material.Regular)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Plumb", style = type.titleLarge, color = colors.labelPrimary)
                Text("Plan, mark and install on your real walls.", style = type.bodySmall, color = colors.labelSecondary)
            }
            // On: the panels stay in view as you turn. Off: pinned in the room, recalled with the chip.
            ToggleButton(checked = state.panelsFollow, onCheckedChange = { onEvent(PlumbEvent.SetPanelsFollow(it)) }) {
                Text(if (state.panelsFollow) "Follow me: on" else "Follow me: off")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Mode.entries.forEach { m ->
                ToggleButton(
                    checked = state.mode == m,
                    onCheckedChange = { onEvent(PlumbEvent.SetMode(m)) },
                    modifier = Modifier.weight(1f),
                ) { Text(m.label) }
            }
        }
        AssistantCard(state.assistant, voice, voiceNotice, onEvent, onTalk)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (state.mode) {
                Mode.SCAN -> ScanSection(state, onEvent, onRequestPermission, onRoomSetup)
                Mode.DESIGN -> DesignSection(state, onEvent)
                Mode.INSTALL -> InstallSection(state, onEvent)
            }
        }
        Text(state.message, style = type.bodyMediumMultiline, color = colors.labelPrimary)
    }
}

@Composable
private fun ScanSection(state: PlumbUiState, onEvent: (PlumbEvent) -> Unit, onRequestPermission: () -> Unit, onRoomSetup: () -> Boolean) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    if (state.scanStatus == ScanStatus.NEEDS_PERMISSION) {
        Text("Plumb needs Spatial Data access to find walls, doors and windows. Nothing leaves the headset.", style = type.bodyMediumMultiline, color = colors.labelSecondary)
        Button(onClick = onRequestPermission, size = ButtonDefaults.Regular) { Text("Allow spatial data") }
        return
    }
    val room = state.room
    RoomSourceSection(state, onEvent, onRoomSetup)
    val hand = room.walls.count { ManualWall.isManual(it.id) }
    Stat("Walls", if (hand > 0) "${room.walls.size} ($hand by hand)" else room.walls.size.toString())
    Stat("Doors · Windows", "${room.count(SurfaceKind.DOOR)} · ${room.count(SurfaceKind.WINDOW)}")
    Stat("Furniture surfaces", room.count(SurfaceKind.FURNITURE).toString())
    Stat("Curved runs · Glass walls", "${room.curves.size} · ${room.walls.count { it.id.startsWith("glass-wall:") }}")
    Stat("Niches · Shelves", "${room.niches.size} · ${room.niches.sumOf { it.shelfYs.size }}")
    val waiting = state.parkedUnits.size + state.parkedServices.size
    if (waiting > 0) Stat("Waiting for their wall", waiting.toString())
    state.selectedWall?.let { w ->
        Stat("Selected wall", "${cm(w.width)} × ${cm(w.height)} cm")
        Stat("Openings kept clear", room.openingsOn(w).size.toString())
    } ?: Text("Tap a highlighted wall to select it.", style = type.bodyMediumMultiline, color = colors.labelSecondary)
}

@Composable
private fun DesignSection(state: PlumbUiState, onEvent: (PlumbEvent) -> Unit) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    Text("Catalog", style = type.labelMedium, color = colors.labelTertiary)
    state.catalog.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { item ->
                ToggleButton(
                    checked = state.selectedItemId == item.id,
                    onCheckedChange = { onEvent(PlumbEvent.PickItem(item.id)) },
                    modifier = Modifier.weight(1f),
                ) { Text(item.name) }
            }
        }
    }
    Text("In the wall", style = type.labelMedium, color = colors.labelTertiary)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ServiceKind.entries.forEach { kind ->
            ToggleButton(
                checked = state.serviceTool == kind,
                onCheckedChange = { onEvent(PlumbEvent.PickService(kind)) },
                modifier = Modifier.weight(1f),
            ) { Text("Trace ${kind.label.lowercase()}") }
        }
    }
    FittingsSection(state, onEvent)
    val u = state.selectedUnit
    if (state.serviceTool != null) {
        Text(
            "${state.services.size} traced. Tap two points on the wall: start, then end. Fixing holes closer than ${cm(dev.plumb.app.domain.install.InstallPlanner.SERVICE_CLEARANCE_M)} cm get flagged.",
            style = type.bodyMediumMultiline, color = colors.labelSecondary,
        )
        Button(onClick = { onEvent(PlumbEvent.ClearServices) }, enabled = state.services.isNotEmpty(), size = ButtonDefaults.Regular) { Text("Clear traced services") }
    } else if (u == null) {
        Text("Tap a wall to place the selected unit. Tap a unit to edit it.", style = type.bodyMediumMultiline, color = colors.labelSecondary)
    } else {
        Text("${u.item.name} · bottom ${cm(u.bottom)} cm", style = type.titleMedium, color = colors.labelPrimary)
        state.conflictsFor(u.id).forEach { Text("⚠ " + it.message, style = type.bodyMedium, color = colors.labelPrimary) }
        Row(Modifier.fillMaxWidth().height(52.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEvent(PlumbEvent.Nudge(-0.05f)) }, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("◀ 5 cm") }
            Button(onClick = { onEvent(PlumbEvent.Nudge(0.05f)) }, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("5 cm ▶") }
        }
        Row(Modifier.fillMaxWidth().height(52.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEvent(PlumbEvent.Raise(0.05f)) }, enabled = u.item.mount != dev.plumb.app.domain.layout.Mount.FLOOR, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Up 5 cm") }
            Button(onClick = { onEvent(PlumbEvent.Raise(-0.05f)) }, enabled = u.item.mount != dev.plumb.app.domain.layout.Mount.FLOOR, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Down 5 cm") }
            Button(onClick = { onEvent(PlumbEvent.DeleteSelected) }, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Delete") }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onEvent(PlumbEvent.AutoFillWall) }, enabled = state.selectedWall != null, size = ButtonDefaults.Regular) { Text("Auto-fill this wall") }
        Button(onClick = { onEvent(PlumbEvent.ClearLayout) }, enabled = state.units.isNotEmpty(), size = ButtonDefaults.Regular) { Text("Clear layout") }
    }
}

/** Fittings the user shows, the guesses they produce and the "nothing here" notes. */
@Composable
private fun FittingsSection(state: PlumbUiState, onEvent: (PlumbEvent) -> Unit) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    Text("Fittings on the wall · guesses what runs behind them", style = type.labelMedium, color = colors.labelTertiary)
    FixtureKind.entries.chunked(4).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { kind ->
                ToggleButton(
                    checked = state.fixtureTool == kind,
                    onCheckedChange = { onEvent(PlumbEvent.PickFixture(kind)) },
                    modifier = Modifier.weight(1f),
                ) { Text(kind.label) }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ToggleButton(
            checked = state.clearTool != null,
            onCheckedChange = { onEvent(PlumbEvent.MarkClear(ServiceKind.entries.toSet())) },
            modifier = Modifier.weight(1f),
        ) { Text("Nothing here") }
        ToggleButton(checked = state.showGuesses, onCheckedChange = { onEvent(PlumbEvent.ShowGuesses(it)) }, modifier = Modifier.weight(1f)) {
            Text(if (state.showGuesses) "Guesses: shown" else "Guesses: hidden")
        }
        Button(onClick = { onEvent(PlumbEvent.RemoveLastFixture) }, enabled = state.fixtures.isNotEmpty(), size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Undo fitting") }
        Button(onClick = { onEvent(PlumbEvent.RemoveLastNote) }, enabled = state.claims.isNotEmpty(), size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Undo note") }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ZoneRules.ALL.forEach { r ->
            ToggleButton(checked = state.zoneRules.id == r.id, onCheckedChange = { onEvent(PlumbEvent.SetZoneRules(r.id)) }, modifier = Modifier.weight(1f)) { Text(r.label) }
        }
    }
    if (state.fixtures.isNotEmpty() || state.claims.isNotEmpty()) {
        Text(
            "${state.fixtures.size} fitting(s) · ${state.zones.size} guessed zone(s) · ${state.claims.size} note(s). " +
                "Amber = likely cable, blue = likely pipe: guesses, not measurements. No band does not mean safe.",
            style = type.bodyMediumMultiline, color = colors.labelSecondary,
        )
    }
}

@Composable
private fun InstallSection(state: PlumbUiState, onEvent: (PlumbEvent) -> Unit) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    val steps = state.plan.steps
    if (steps.isEmpty()) {
        Text("No units yet. Design a layout first.", style = type.bodyMediumMultiline, color = colors.labelSecondary)
        return
    }
    Text("Step ${state.currentStep + 1} of ${steps.size} · ${state.doneSteps.size} done", style = type.labelMedium, color = colors.labelTertiary)
    steps.forEach { s ->
        val done = s.index in state.doneSteps
        ToggleButton(
            checked = s.index == state.currentStep,
            onCheckedChange = { onEvent(PlumbEvent.GoToStep(s.index)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text((if (done) "✓ " else "${s.index + 1}. ") + s.title) }
    }
    steps.getOrNull(state.currentStep)?.let { Text(it.detail, style = type.bodyMediumMultiline, color = colors.labelSecondary) }
    Row(Modifier.fillMaxWidth().height(52.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onEvent(PlumbEvent.CompleteStep) }, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Mark step done") }
        Button(onClick = { onEvent(PlumbEvent.ResetSteps) }, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Restart") }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, style = type.bodyMedium, color = colors.labelSecondary)
        Text(value, style = type.bodyMedium, color = colors.labelPrimary)
    }
}

/**
 * Where the walls come from. A headset only reports the room after its own room setup, and a
 * custom background has no room at all, so offer both ways out: the system room setup, or
 * drawing the walls by hand on the floor.
 */
@Composable
private fun RoomSourceSection(state: PlumbUiState, onEvent: (PlumbEvent) -> Unit, onRoomSetup: () -> Boolean) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    var notice by remember { mutableStateOf<String?>(null) }
    val scanned = state.room.walls.count { !ManualWall.isManual(it.id) }
    if (scanned == 0 && !state.wallTool) {
        Text(
            "No walls from the headset yet. If this room hasn't been set up on the headset, run its room setup and come back; " +
                "the walls load by themselves. Or draw the walls by hand.",
            style = type.bodyMediumMultiline, color = colors.labelSecondary,
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                notice = if (onRoomSetup()) "Room setup opened. Scan the room there, then come back: the walls load by themselves."
                else "Room setup isn't available from here. Open it from the headset's settings, or draw the walls by hand."
            },
            size = ButtonDefaults.Regular, modifier = Modifier.weight(1f),
        ) { Text("Run room setup") }
        ToggleButton(checked = state.wallTool, onCheckedChange = { onEvent(PlumbEvent.DrawWalls(it)) }, modifier = Modifier.weight(1f)) {
            Text(if (state.wallTool) "Stop drawing" else "Draw walls by hand")
        }
    }
    if (state.wallTool) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEvent(PlumbEvent.CloseRoom) }, enabled = state.cornerChain >= 2, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Close room") }
            Button(onClick = { onEvent(PlumbEvent.UndoManualWall) }, enabled = state.manualWalls.isNotEmpty(), size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Undo wall") }
        }
        // The launch point is not always on the floor: let the user line the floor tint up first.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEvent(PlumbEvent.NudgeFloor(-FLOOR_STEP_M)) }, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Floor down 5 cm") }
            Button(onClick = { onEvent(PlumbEvent.NudgeFloor(FLOOR_STEP_M)) }, size = ButtonDefaults.Regular, modifier = Modifier.weight(1f)) { Text("Floor up 5 cm") }
        }
    } else if (state.manualWalls.isNotEmpty()) {
        Text(
            "Hand-drawn walls are kept where you drew them. If they no longer line up with the real walls " +
                "(the headset re-centred), remove them and draw again before you drill.",
            style = type.bodySmall, color = colors.labelSecondary,
        )
        Button(onClick = { onEvent(PlumbEvent.ClearManualWalls) }, size = ButtonDefaults.Regular) { Text("Remove hand-drawn walls") }
    }
    notice?.let { Text(it, style = type.bodySmall, color = colors.labelSecondary) }
}

private const val FLOOR_STEP_M = 0.05f
