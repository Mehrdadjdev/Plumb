package dev.plumb.app.ui.plumb

import dev.plumb.app.data.room.ScanStatus
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.install.InstallPlan
import dev.plumb.app.domain.install.InstallPlanner
import dev.plumb.app.domain.layout.AutoFill
import dev.plumb.app.domain.layout.CatalogItem
import dev.plumb.app.domain.layout.Conflict
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.domain.layout.PlacedUnit
import dev.plumb.app.domain.model.HiddenService
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.SavedLayout
import dev.plumb.app.domain.model.SavedUnit
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.WallPoint

/** The three jobs Plumb does on the same room model. */
enum class Mode(val label: String) { SCAN("Scan"), DESIGN("Design"), INSTALL("Install") }

/** One bill-of-materials row. */
data class BomLine(val item: CatalogItem, val count: Int) {
    val totalEur: Int get() = item.priceEur * count
}

/** Immutable screen state. Derived fields are computed by [reduce], never mutated in place. */
data class PlumbUiState(
    val mode: Mode = Mode.SCAN,
    val scanStatus: ScanStatus = ScanStatus.IDLE,
    val room: RoomModel = RoomModel.EMPTY,
    val catalog: List<CatalogItem> = emptyList(),
    val selectedWallId: String? = null,
    val selectedItemId: String? = null,
    val units: List<PlacedUnit> = emptyList(),
    val selectedUnitId: String? = null,
    val conflicts: List<Conflict> = emptyList(),
    val plan: InstallPlan = InstallPlan.EMPTY,
    val currentStep: Int = 0,
    val doneSteps: Set<Int> = emptySet(),
    val message: String = "Waiting for spatial data permission…",
    val nextUnitNumber: Int = 1,
    /** Pipes and cables traced inside walls. */
    val services: List<HiddenService> = emptyList(),
    /** When set, wall taps in DESIGN trace a service of this kind instead of placing a unit. */
    val serviceTool: ServiceKind? = null,
    /** First point of a service being traced. */
    val pendingServiceStart: Pair<String, WallPoint>? = null,
    val nextServiceNumber: Int = 1,
) {
    val selectedWall get() = room.surface(selectedWallId)
    val selectedItem get() = catalog.firstOrNull { it.id == selectedItemId }
    val selectedUnit get() = units.firstOrNull { it.id == selectedUnitId }
    val bom: List<BomLine>
        get() = units.groupBy { it.item.id }.map { (_, list) -> BomLine(list.first().item, list.size) }.sortedBy { it.item.name }
    val totalEur: Int get() = bom.sumOf { it.totalEur }
    fun conflictsFor(unitId: String) = conflicts.filter { it.unitId == unitId }
}

sealed interface PlumbEvent {
    data class PermissionResult(val granted: Boolean) : PlumbEvent
    data class ScanStatusChanged(val status: ScanStatus) : PlumbEvent
    data class RoomUpdated(val room: RoomModel) : PlumbEvent
    data class SetMode(val mode: Mode) : PlumbEvent
    data class SelectWall(val wallId: String) : PlumbEvent
    data class PickItem(val itemId: String) : PlumbEvent
    /** A tap on a wall surface at [hit] (tracking space). */
    data class TapWall(val wallId: String, val hit: Vec3) : PlumbEvent
    data class SelectUnit(val unitId: String?) : PlumbEvent
    data class Nudge(val deltaM: Float) : PlumbEvent
    data class Raise(val deltaM: Float) : PlumbEvent
    data object DeleteSelected : PlumbEvent
    data object ClearLayout : PlumbEvent
    data class PickService(val kind: ServiceKind) : PlumbEvent
    data object ClearServices : PlumbEvent
    /** Fill the selected wall with base and wall cabinets that pass every room check. */
    data object AutoFillWall : PlumbEvent
    /** Puts a saved layout back on the walls that are still detected. */
    data class RestoreLayout(val layout: SavedLayout) : PlumbEvent
    data class GoToStep(val index: Int) : PlumbEvent
    data object CompleteStep : PlumbEvent
    data object ResetSteps : PlumbEvent
}

/** Pure reducer: every UI rule lives here so it can be unit-tested without the SDK. */
fun reduce(state: PlumbUiState, event: PlumbEvent): PlumbUiState = when (event) {
    is PlumbEvent.PermissionResult ->
        if (event.granted) state.copy(scanStatus = ScanStatus.SCANNING, message = "Look around slowly so Plumb can find walls.")
        else state.copy(scanStatus = ScanStatus.NEEDS_PERMISSION, message = "Spatial data permission is needed to see your walls.")

    is PlumbEvent.ScanStatusChanged -> state.copy(scanStatus = event.status)

    is PlumbEvent.RoomUpdated -> {
        // Walls the user is working on stay pinned if a tracking update briefly drops them,
        // so a transient plane loss never wipes the layout.
        val inUse = (state.units.map { it.wallId } + state.services.map { it.wallId } + listOfNotNull(state.selectedWallId)).toSet()
        val pinned = inUse.filter { event.room.surface(it) == null }.mapNotNull { state.room.surface(it) }
        val room = if (pinned.isEmpty()) event.room else RoomModel(event.room.surfaces + pinned)
        val keepWall = state.selectedWallId?.takeIf { room.surface(it) != null }
        val units = state.units.filter { room.surface(it.wallId) != null }
        val msg = if (state.mode == Mode.SCAN) scanMessage(room, keepWall, state.scanStatus) else state.message
        derive(state.copy(room = room, selectedWallId = keepWall, units = units, message = msg))
    }

    is PlumbEvent.SetMode -> {
        val msg = when (event.mode) {
            Mode.SCAN -> scanMessage(state.room, state.selectedWallId, state.scanStatus)
            Mode.DESIGN -> if (state.selectedWallId == null) "Tap a wall first, then pick a unit." else "Pick a unit, then tap the wall where it goes."
            Mode.INSTALL -> if (state.units.isEmpty()) "Add units in Design first." else "Follow the steps. Markers show where to work."
        }
        state.copy(mode = event.mode, message = msg, serviceTool = null, pendingServiceStart = null, currentStep = state.currentStep.coerceAtMost((state.plan.steps.size - 1).coerceAtLeast(0)))
    }

    is PlumbEvent.SelectWall ->
        if (state.room.surface(event.wallId) == null) state
        else state.copy(selectedWallId = event.wallId, message = wallMessage(state.room, event.wallId))

    is PlumbEvent.PickItem -> {
        val item = state.catalog.firstOrNull { it.id == event.itemId }
        if (item == null) state
        else state.copy(selectedItemId = item.id, serviceTool = null, pendingServiceStart = null, mode = Mode.DESIGN, message = "Tap the wall where the ${item.name} goes.")
    }

    is PlumbEvent.PickService -> state.copy(
        serviceTool = event.kind, pendingServiceStart = null, selectedItemId = null, mode = Mode.DESIGN,
        message = "Tap where the ${event.kind.label.lowercase()} starts on the wall.",
    )

    is PlumbEvent.RestoreLayout -> restore(state, event.layout)

    PlumbEvent.AutoFillWall -> autoFill(state)

    PlumbEvent.ClearServices -> derive(state.copy(services = emptyList(), pendingServiceStart = null, message = "Hidden services cleared."))

    is PlumbEvent.TapWall -> tapWall(state, event)

    is PlumbEvent.SelectUnit -> state.copy(
        selectedUnitId = event.unitId?.takeIf { id -> state.units.any { it.id == id } },
        message = state.units.firstOrNull { it.id == event.unitId }?.let { "${it.item.name} selected. Nudge, raise or delete." } ?: state.message,
    )

    is PlumbEvent.Nudge -> editSelected(state) { u, wall -> LayoutEngine.nudge(u, event.deltaM, wall) }
    is PlumbEvent.Raise -> editSelected(state) { u, _ -> LayoutEngine.raise(u, event.deltaM) }

    PlumbEvent.DeleteSelected -> {
        val id = state.selectedUnitId
        if (id == null) state else derive(state.copy(units = state.units.filterNot { it.id == id }, selectedUnitId = null, message = "Unit removed."))
    }

    PlumbEvent.ClearLayout -> derive(state.copy(units = emptyList(), selectedUnitId = null, message = "Layout cleared."))

    is PlumbEvent.GoToStep -> if (state.plan.steps.isEmpty()) state else state.copy(currentStep = event.index.coerceIn(0, state.plan.steps.size - 1))

    PlumbEvent.CompleteStep -> {
        if (state.plan.steps.isEmpty()) state
        else {
            val done = state.doneSteps + state.currentStep
            val next = (state.currentStep + 1).coerceAtMost(state.plan.steps.size - 1)
            val msg = if (done.size == state.plan.steps.size) "All ${done.size} steps done. Nice work." else state.message
            state.copy(doneSteps = done, currentStep = next, message = msg)
        }
    }

    PlumbEvent.ResetSteps -> state.copy(doneSteps = emptySet(), currentStep = 0)
}

private fun tapWall(state: PlumbUiState, event: PlumbEvent.TapWall): PlumbUiState {
    val wall = state.room.surface(event.wallId) ?: return state
    state.serviceTool?.takeIf { state.mode == Mode.DESIGN }?.let { return traceService(state, wall, it, event.hit) }
    val item = state.selectedItem
    if (state.mode != Mode.DESIGN || item == null) {
        return state.copy(selectedWallId = wall.id, message = wallMessage(state.room, wall.id))
    }
    val id = "U${state.nextUnitNumber}"
    val unit = LayoutEngine.place(id, item, wall, event.hit, state.room.floorY, state.units)
    val next = derive(
        state.copy(
            selectedWallId = wall.id, units = state.units + unit, selectedUnitId = id,
            nextUnitNumber = state.nextUnitNumber + 1,
        )
    )
    val issue = next.conflictsFor(id).firstOrNull()
    val fromLeft = InstallPlanner.cm(LayoutEngine.fromLeftEnd(unit, wall))
    return next.copy(message = issue?.let { "⚠ ${it.message}. Nudge it clear." } ?: "${item.name} placed $fromLeft cm from the wall's left end.")
}

private fun autoFill(state: PlumbUiState): PlumbUiState {
    val wall = state.selectedWall ?: return state.copy(message = "Select a wall first.")
    val r = AutoFill.fill(wall, state.room, state.units, state.services, state.catalog, state.nextUnitNumber)
    if (r.units.isEmpty()) return state.copy(message = "No free run on this wall: openings, furniture or services are in the way.")
    val next = derive(state.copy(units = state.units + r.units, nextUnitNumber = r.nextNumber, selectedUnitId = null, serviceTool = null, pendingServiceStart = null))
    val run = InstallPlanner.cm(r.units.sumOf { it.item.width.toDouble() }.toFloat())
    val shiftCm = InstallPlanner.cm(kotlin.math.abs(r.wallRowShiftM))
    val shiftNote = when {
        r.wallRowShiftM < 0f -> " Wall row lowered $shiftCm cm to stay clear."
        r.wallRowShiftM > 0f -> " Wall row raised $shiftCm cm to stay clear."
        else -> ""
    }
    return next.copy(message = "Added ${r.baseCount} base + ${r.wallCount} wall cabinets ($run cm), clear of openings, furniture and services.$shiftNote")
}

private fun restore(state: PlumbUiState, saved: SavedLayout): PlumbUiState {
    if (state.units.isNotEmpty() || state.services.isNotEmpty()) return state
    val units = saved.units.mapNotNull { su ->
        val item = state.catalog.firstOrNull { it.id == su.itemId } ?: return@mapNotNull null
        if (state.room.surface(su.wallId) == null) return@mapNotNull null
        PlacedUnit(su.id, item, su.wallId, su.offset, su.bottom)
    }
    val services = saved.services.filter { state.room.surface(it.wallId) != null }
    if (units.isEmpty() && services.isEmpty()) return state
    return derive(
        state.copy(
            units = units, services = services,
            selectedWallId = units.firstOrNull()?.wallId ?: services.first().wallId,
            nextUnitNumber = maxOf(saved.nextUnitNumber, state.nextUnitNumber),
            nextServiceNumber = maxOf(saved.nextServiceNumber, state.nextServiceNumber),
            message = "Restored your last layout: ${units.size} unit(s), ${services.size} traced service(s).",
        )
    )
}

/** Snapshot of what [restore] needs, for saving. */
fun PlumbUiState.toSaved(): SavedLayout = SavedLayout(
    units.map { SavedUnit(it.id, it.item.id, it.wallId, it.offset, it.bottom) }, services, nextUnitNumber, nextServiceNumber,
)

private fun traceService(state: PlumbUiState, wall: Surface, kind: ServiceKind, hit: Vec3): PlumbUiState {
    val p = WallPoint(LayoutEngine.snap(wall.along(hit)), LayoutEngine.snap(hit.y - state.room.floorY))
    val start = state.pendingServiceStart
    if (start == null || start.first != wall.id) {
        return state.copy(selectedWallId = wall.id, pendingServiceStart = wall.id to p, message = "Now tap where the ${kind.label.lowercase()} ends.")
    }
    val end = HiddenService.snapToAxis(start.second, p)
    val svc = HiddenService("S${state.nextServiceNumber}", kind, wall.id, start.second, end)
    if (svc.length < 0.05f) return state.copy(message = "Too short. Tap a point further along the ${kind.label.lowercase()}.")
    val next = derive(state.copy(services = state.services + svc, pendingServiceStart = null, nextServiceNumber = state.nextServiceNumber + 1))
    val flagged = next.plan.drills.count { it.hazard != null }
    return next.copy(
        message = "${kind.label} traced, ${InstallPlanner.cm(svc.length)} cm. " +
            if (flagged > 0) "⚠ $flagged fixing hole(s) too close." else "No fixing holes within ${InstallPlanner.cm(InstallPlanner.SERVICE_CLEARANCE_M)} cm.",
    )
}

private fun editSelected(state: PlumbUiState, edit: (PlacedUnit, dev.plumb.app.domain.model.Surface) -> PlacedUnit): PlumbUiState {
    val u = state.selectedUnit ?: return state
    val wall = state.room.surface(u.wallId) ?: return state
    val moved = edit(u, wall)
    return derive(state.copy(units = state.units.map { if (it.id == u.id) moved else it }))
}

/** Recomputes conflicts and the install plan whenever layout or room changes. */
private fun derive(state: PlumbUiState): PlumbUiState {
    val plan = InstallPlanner.plan(state.units, state.services)
    val step = state.currentStep.coerceIn(0, (plan.steps.size - 1).coerceAtLeast(0))
    val serviceConflicts = plan.drills.filter { it.unsafe }.groupBy { it.unitId }.map { (unitId, holes) ->
        val worst = holes.minBy { it.hazardDistance }
        Conflict.NearService(unitId, worst.hazard!!, InstallPlanner.cm(worst.hazardDistance))
    }
    return state.copy(
        conflicts = LayoutEngine.conflicts(state.units, state.room) + serviceConflicts,
        plan = plan,
        currentStep = step,
        doneSteps = if (plan.steps.size != state.plan.steps.size) emptySet() else state.doneSteps,
    )
}

private fun scanMessage(room: RoomModel, selectedWallId: String?, status: ScanStatus): String {
    val walls = room.walls.size
    return when {
        walls == 0 && status == ScanStatus.IDLE -> "Waiting for spatial data permission…"
        walls == 0 && status == ScanStatus.NEEDS_PERMISSION -> "Spatial data permission is needed to see your walls."
        walls == 0 -> "Looking for walls… look around slowly."
        selectedWallId == null -> "Found $walls walls. Tap the wall you want to work on."
        else -> wallMessage(room, selectedWallId)
    }
}

private fun wallMessage(room: RoomModel, wallId: String): String {
    val w = room.surface(wallId) ?: return ""
    val openings = room.openingsOn(w).size
    val extra = if (openings > 0) " · $openings opening${if (openings > 1) "s" else ""} kept clear" else ""
    return "Wall ${InstallPlanner.cm(w.width)} × ${InstallPlanner.cm(w.height)} cm$extra. Switch to Design to add units."
}
