package dev.plumb.app.ui.plumb

import dev.plumb.app.domain.room.ManualWall

import dev.plumb.app.data.room.ScanStatus
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.infra.ClearClaim
import dev.plumb.app.domain.infra.Fixture
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.infra.InferredZone
import dev.plumb.app.domain.infra.ZoneRules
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
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.domain.model.WallPoint
import dev.plumb.app.domain.model.WallSignature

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
    /** Saved units whose wall is not detected right now: kept and saved, never drawn. */
    val parkedUnits: List<SavedUnit> = emptyList(),
    /** Traced services whose wall is not detected right now. */
    val parkedServices: List<HiddenService> = emptyList(),
    /** Sizes of the walls items refer to, so they can find the wall again under a new id. */
    val wallSignatures: Map<String, WallSignature> = emptyMap(),
    /** Panels ride along with the head instead of staying where they were docked. */
    val panelsFollow: Boolean = false,
    /** Bumped by "Bring panels here"; the scene re-centres the panels on each change. */
    val panelRecall: Int = 0,
    /** Sockets, switches, sinks… the user showed on walls. */
    val fixtures: List<Fixture> = emptyList(),
    val parkedFixtures: List<Fixture> = emptyList(),
    /** The user's own "nothing runs here" knowledge. */
    val claims: List<ClearClaim> = emptyList(),
    val parkedClaims: List<ClearClaim> = emptyList(),
    /** Ids of fittings and notes in the order they were added, so "undo" takes back the latest. Not saved. */
    val infraHistory: List<String> = emptyList(),
    /** Walls marked by hand on the floor (see [ManualWall]); merged into the room by the ViewModel. */
    val manualWalls: List<ManualWall> = emptyList(),
    val nextManualWallNumber: Int = 1,
    /** "Draw walls" tool: floor taps mark wall corners. */
    val wallTool: Boolean = false,
    val firstCorner: Vec3? = null,
    val lastCorner: Vec3? = null,
    /** Walls added since [firstCorner], to know when the room can be closed. */
    val cornerChain: Int = 0,
    /** Floor point under the user at launch (Stage origin in tracking space). */
    val launchFloor: Vec3? = null,
    /** User correction to the floor height used for drawing (the launch point is not always on the floor). */
    val floorNudge: Float = 0f,
    /** Where pipes and cables probably run, guessed from [fixtures] minus [claims]. Derived. */
    val zones: List<InferredZone> = emptyList(),
    val zoneRules: ZoneRules = ZoneRules.DIN_18015_3,
    val showGuesses: Boolean = true,
    /** When set, wall taps in DESIGN mark a fitting of this kind. */
    val fixtureTool: FixtureKind? = null,
    /** When set, two wall taps mark a stretch where none of these services run. */
    val clearTool: Set<ServiceKind>? = null,
    val pendingClearStart: Pair<String, WallPoint>? = null,
    val nextFixtureNumber: Int = 1,
    val nextClaimNumber: Int = 1,
    val assistant: AssistantState = AssistantState(),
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
    data class SetPanelsFollow(val follow: Boolean) : PlumbEvent
    data object BringPanels : PlumbEvent
    /** Next wall taps mark fittings of [kind]. */
    data class PickFixture(val kind: FixtureKind) : PlumbEvent
    data object RemoveLastFixture : PlumbEvent
    /** Takes back the most recent "nothing here" note. */
    data object RemoveLastNote : PlumbEvent
    /** Next two wall taps mark a stretch carrying none of [kinds]. */
    data class MarkClear(val kinds: Set<ServiceKind>) : PlumbEvent
    /** The whole of [wallId] (default: the selected wall) carries none of [kinds]. */
    data class DeclareWallClear(val kinds: Set<ServiceKind>, val wallId: String? = null) : PlumbEvent
    data object ClearInfrastructure : PlumbEvent
    /** Turns the "draw walls by hand" tool on or off. */
    data class DrawWalls(val on: Boolean) : PlumbEvent
    /** Joins the last corner back to the first. */
    data object CloseRoom : PlumbEvent
    data object UndoManualWall : PlumbEvent
    data object ClearManualWalls : PlumbEvent
    /** Moves the drawing floor (and the hand-drawn walls) up or down. */
    data class NudgeFloor(val deltaM: Float) : PlumbEvent
    /** Platform: where the floor is under the user at launch. */
    data class LaunchFloor(val at: Vec3) : PlumbEvent
    data class SetZoneRules(val id: String) : PlumbEvent
    data class ShowGuesses(val show: Boolean) : PlumbEvent
    /** Something the user said to the assistant: speech, typed text or a tapped suggestion. */
    data class Say(val text: String) : PlumbEvent
    /** Platform: Claude's reading of [heard] (see [ClaudeCommands]). */
    data class Interpreted(val heard: String, val result: Interpretation) : PlumbEvent
    /** Platform: whether Claude is available to interpret free speech. */
    data class SetSmart(val on: Boolean) : PlumbEvent
    data class GoToStep(val index: Int) : PlumbEvent
    data object CompleteStep : PlumbEvent
    data object ResetSteps : PlumbEvent
}

/** Pure reducer: every UI rule lives here so it can be unit-tested without the SDK. */
fun reduce(state: PlumbUiState, event: PlumbEvent): PlumbUiState =
    if (event is PlumbEvent.Say) Assistant.hear(state, event.text, ::reduce)
    else if (event is PlumbEvent.Interpreted) Assistant.applyInterpretation(state, event.heard, event.result, ::reduce)
    else if (event is PlumbEvent.SetSmart) state.copy(assistant = state.assistant.copy(smart = event.on))
    else Assistant.observe(state, reduceCore(state, event))

private fun reduceCore(state: PlumbUiState, event: PlumbEvent): PlumbUiState = when (event) {
    is PlumbEvent.Say, is PlumbEvent.Interpreted, is PlumbEvent.SetSmart -> state
    is PlumbEvent.PermissionResult ->
        if (event.granted) state.copy(scanStatus = ScanStatus.SCANNING, message = "Look around slowly so Plumb can find walls.")
        else state.copy(scanStatus = ScanStatus.NEEDS_PERMISSION, message = "Spatial data permission is needed to see your walls.")

    is PlumbEvent.ScanStatusChanged -> state.copy(scanStatus = event.status)

    is PlumbEvent.RoomUpdated -> {
        val attached = attach(state, event.room)
        val keepWall = attached.selectedWallId?.takeIf { event.room.surface(it) != null }
        val msg = when {
            attached.message != state.message -> attached.message
            state.mode == Mode.SCAN -> scanMessage(event.room, keepWall, state.scanStatus)
            else -> state.message
        }
        derive(attached.copy(room = event.room, selectedWallId = keepWall, message = msg))
    }

    is PlumbEvent.SetMode -> {
        val msg = when (event.mode) {
            Mode.SCAN -> scanMessage(state.room, state.selectedWallId, state.scanStatus)
            Mode.DESIGN -> if (state.selectedWallId == null) "Tap a wall first, then pick a unit." else "Pick a unit, then tap the wall where it goes."
            Mode.INSTALL -> if (state.units.isEmpty()) "Add units in Design first." else "Follow the steps. Markers show where to work."
        }
        state.copy(mode = event.mode, message = msg, serviceTool = null, pendingServiceStart = null, fixtureTool = null, clearTool = null, pendingClearStart = null, currentStep = state.currentStep.coerceAtMost((state.plan.steps.size - 1).coerceAtLeast(0)))
    }

    is PlumbEvent.SelectWall ->
        if (state.room.surface(event.wallId) == null) state
        else state.copy(selectedWallId = event.wallId, message = wallMessage(state.room, event.wallId))

    is PlumbEvent.PickItem -> {
        val item = state.catalog.firstOrNull { it.id == event.itemId }
        if (item == null) state
        else state.withoutTools().copy(selectedItemId = item.id, mode = Mode.DESIGN, message = "Tap the wall where the ${item.name} goes.")
    }

    is PlumbEvent.PickService -> state.withoutTools().copy(
        serviceTool = event.kind, mode = Mode.DESIGN,
        message = "Tap where the ${event.kind.label.lowercase()} starts on the wall.",
    )

    is PlumbEvent.RestoreLayout -> restore(state, event.layout)

    PlumbEvent.AutoFillWall -> autoFill(state)

    is PlumbEvent.SetPanelsFollow -> state.copy(
        panelsFollow = event.follow,
        message = if (event.follow) "Panels now stay in view as you turn." else "Panels pinned here. Tap \"Bring panels here\" low in your view to call them back.",
    )

    PlumbEvent.BringPanels -> state.copy(panelRecall = state.panelRecall + 1)

    is PlumbEvent.PickFixture, PlumbEvent.RemoveLastFixture, PlumbEvent.RemoveLastNote, is PlumbEvent.MarkClear, is PlumbEvent.DeclareWallClear,
    // Full derive, not just the zones: drill warnings and conflicts must follow every fitting or note at once.
    PlumbEvent.ClearInfrastructure, is PlumbEvent.SetZoneRules, is PlumbEvent.ShowGuesses -> reduceInfra(state, event)?.let(::derive) ?: state

    is PlumbEvent.DrawWalls, PlumbEvent.CloseRoom, PlumbEvent.UndoManualWall, PlumbEvent.ClearManualWalls, is PlumbEvent.NudgeFloor,
    is PlumbEvent.LaunchFloor -> reduceManualWalls(state, event) ?: state

    PlumbEvent.ClearServices -> derive(state.copy(services = emptyList(), parkedServices = emptyList(), pendingServiceStart = null, message = "Hidden services cleared."))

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

    PlumbEvent.ClearLayout -> derive(state.copy(units = emptyList(), parkedUnits = emptyList(), selectedUnitId = null, message = "Layout cleared."))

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
    // While drawing walls, a tap on a wall (near its base, where corners are) still marks a corner.
    if (event.wallId == FLOOR_PAD_ID || state.wallTool) return tapFloor(state, event.hit)
    val wall = state.room.surface(event.wallId) ?: return state
    tapInfra(state, wall, event.hit)?.let { return derive(it) }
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
    if (state.units.isNotEmpty() || state.services.isNotEmpty() || state.fixtures.isNotEmpty() || state.claims.isNotEmpty()) return state
    val parked = state.copy(
        units = emptyList(), services = emptyList(), fixtures = emptyList(), claims = emptyList(),
        parkedUnits = saved.units, parkedServices = saved.services,
        parkedFixtures = saved.fixtures, parkedClaims = saved.claims,
        nextFixtureNumber = maxOf(saved.nextFixtureNumber, state.nextFixtureNumber),
        nextClaimNumber = maxOf(saved.nextClaimNumber, state.nextClaimNumber),
        zoneRules = saved.zoneRulesId?.let { ZoneRules.byId(it) } ?: state.zoneRules,
        wallSignatures = state.wallSignatures + saved.walls,
        nextUnitNumber = maxOf(saved.nextUnitNumber, state.nextUnitNumber),
        nextServiceNumber = maxOf(saved.nextServiceNumber, state.nextServiceNumber),
    )
    val next = attach(parked, state.room)
    if (next.units.isEmpty() && next.services.isEmpty() && next.fixtures.isEmpty() && next.claims.isEmpty()) return next.copy(message = state.message)
    val waiting = next.parkedUnits.size + next.parkedServices.size + next.parkedFixtures.size + next.parkedClaims.size
    val infra = if (next.fixtures.isEmpty()) "" else ", ${next.fixtures.size} fitting(s)"
    return derive(
        next.copy(
            selectedWallId = next.units.firstOrNull()?.wallId ?: next.services.firstOrNull()?.wallId ?: next.fixtures.firstOrNull()?.wallId ?: next.claims.first().wallId,
            message = "Restored your last layout: ${next.units.size} unit(s), ${next.services.size} traced service(s)$infra." +
                if (waiting > 0) " $waiting item(s) wait for their wall." else "",
        )
    )
}

/**
 * Puts every unit and service on a detected wall. An item whose wall id is gone moves to the
 * one detected wall of the same size (tracking re-localised and renumbered the planes); with no
 * unique match it is parked: kept and saved, but not drawn on a wall that is no longer there.
 */
internal fun attach(state: PlumbUiState, room: RoomModel): PlumbUiState {
    val sigs = HashMap(state.wallSignatures)
    // Learn sizes from the room the items were last seen on.
    (state.units.map { it.wallId } + state.services.map { it.wallId } + state.fixtures.map { it.wallId } + state.claims.map { it.wallId }).forEach { id ->
        state.room.surface(id)?.let { sigs[id] = WallSignature.of(it) }
    }
    val liveWalls = room.walls
    val remap = HashMap<String, String?>()
    fun target(id: String): String? = remap.getOrPut(id) {
        if (room.surface(id)?.kind == SurfaceKind.WALL) return@getOrPut id
        val sig = sigs[id] ?: return@getOrPut null
        liveWalls.filter { sig.matches(it) }.singleOrNull()?.id
    }
    val allUnits = state.units.map { SavedUnit(it.id, it.item.id, it.wallId, it.offset, it.bottom) } + state.parkedUnits
    val allServices = state.services + state.parkedServices
    val placed = ArrayList<PlacedUnit>()
    val parkedUnits = ArrayList<SavedUnit>()
    var moved = 0; var duplicates = 0
    // Units already on their own wall first, so a re-attached copy never displaces them.
    allUnits.sortedBy { if (target(it.wallId) == it.wallId) 0 else 1 }.forEach { su ->
        val t = target(su.wallId)
        val item = state.catalog.firstOrNull { it.id == su.itemId }
        when {
            item == null -> Unit
            t == null -> parkedUnits += su
            else -> {
                val u = PlacedUnit(su.id, item, t, su.offset, su.bottom)
                if (t != su.wallId && placed.any { it.wallId == t && LayoutEngine.overlaps(it, u) }) duplicates++
                else { placed += u; if (t != su.wallId) moved++ }
            }
        }
    }
    val services = ArrayList<HiddenService>()
    val parkedServices = ArrayList<HiddenService>()
    allServices.forEach { s ->
        val t = target(s.wallId)
        when {
            t == null -> parkedServices += s
            t == s.wallId -> services += s
            else -> { services += s.copy(wallId = t); moved++ }
        }
    }
    val fixtures = ArrayList<Fixture>()
    val parkedFixtures = ArrayList<Fixture>()
    (state.fixtures + state.parkedFixtures).forEach { f ->
        val t = target(f.wallId)
        when {
            t == null -> parkedFixtures += f
            t == f.wallId -> fixtures += f
            else -> { fixtures += f.copy(wallId = t); moved++ }
        }
    }
    val claims = ArrayList<ClearClaim>()
    val parkedClaims = ArrayList<ClearClaim>()
    // Notes remove guesses, so they never follow a size match (it may be the opposite wall):
    // they wait for their own wall, and the guesses show there again until then.
    (state.claims + state.parkedClaims).forEach { c ->
        if (room.surface(c.wallId)?.kind == SurfaceKind.WALL) claims += c else parkedClaims += c
    }
    // Keep sizes only for walls still referenced, under their current ids too.
    val referenced = (placed.map { it.wallId } + services.map { it.wallId } + parkedUnits.map { it.wallId } + parkedServices.map { it.wallId } +
        (fixtures + parkedFixtures).map { it.wallId } + (claims + parkedClaims).map { it.wallId }).toSet()
    referenced.forEach { id -> room.surface(id)?.let { sigs[id] = WallSignature.of(it) } }
    val keptSigs = sigs.filterKeys { it in referenced }
    val parkedNow = parkedUnits.size + parkedServices.size + parkedFixtures.size + parkedClaims.size
    val parkedBefore = state.parkedUnits.size + state.parkedServices.size + state.parkedFixtures.size + state.parkedClaims.size
    val message = when {
        moved > 0 -> "Wall found again under a new scan: moved $moved item(s) back onto it" +
            (if (duplicates > 0) ", skipped $duplicates duplicate cabinet(s)." else ".")
        parkedNow > parkedBefore -> "$parkedNow item(s) wait for their wall to be detected again."
        else -> state.message
    }
    val selected = state.selectedWallId?.let { target(it) ?: it }
    return state.copy(
        units = placed.sortedBy { unitNumber(it.id) },
        services = services,
        parkedUnits = parkedUnits,
        parkedServices = parkedServices,
        fixtures = fixtures,
        parkedFixtures = parkedFixtures,
        claims = claims,
        parkedClaims = parkedClaims,
        wallSignatures = keptSigs,
        selectedWallId = selected,
        selectedUnitId = state.selectedUnitId?.takeIf { id -> placed.any { it.id == id } },
        message = message,
    )
}

private fun unitNumber(id: String): Int = id.drop(1).toIntOrNull() ?: Int.MAX_VALUE

/** Snapshot of what [restore] needs, for saving. */
fun PlumbUiState.toSaved(): SavedLayout {
    val units = units.map { SavedUnit(it.id, it.item.id, it.wallId, it.offset, it.bottom) } + parkedUnits
    val services = services + parkedServices
    val fixtures = fixtures + parkedFixtures
    val claims = claims + parkedClaims
    val ids = (units.map { it.wallId } + services.map { it.wallId } + fixtures.map { it.wallId } + claims.map { it.wallId }).toSet()
    val walls = ids.mapNotNull { id -> (room.surface(id)?.let { WallSignature.of(it) } ?: wallSignatures[id])?.let { id to it } }.toMap()
    return SavedLayout(
        units, services, nextUnitNumber, nextServiceNumber, walls, fixtures, claims, nextFixtureNumber, nextClaimNumber, zoneRules.id,
        manualWalls = manualWalls, nextManualWallNumber = nextManualWallNumber,
    )
}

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
private fun derive(input: PlumbUiState): PlumbUiState {
    val state = deriveInfra(input)
    val plan = InstallPlanner.plan(state.units, state.services, state.zones)
    val step = state.currentStep.coerceIn(0, (plan.steps.size - 1).coerceAtLeast(0))
    val serviceConflicts = plan.drills.filter { it.unsafe }.groupBy { it.unitId }.map { (unitId, holes) ->
        val worst = holes.minBy { it.hazardDistance }
        Conflict.NearService(unitId, worst.hazard!!, InstallPlanner.cm(worst.hazardDistance))
    }
    val guessConflicts = plan.drills.filter { it.suspicious }.groupBy { it.unitId }
        .filterKeys { id -> serviceConflicts.none { it.unitId == id } }
        .map { (unitId, holes) -> Conflict.InGuessedZone(unitId, holes.maxBy { it.suspect!!.confidence }.suspect!!.kind) }
    return state.copy(
        conflicts = LayoutEngine.conflicts(state.units, state.room) + serviceConflicts + guessConflicts,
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
        walls == 0 -> "No walls yet. Run the headset's room setup, or draw the walls by hand."
        selectedWallId == null -> "Found $walls walls${roomExtras(room)}. Tap the wall you want to work on."
        else -> wallMessage(room, selectedWallId)
    }
}

private fun roomExtras(room: RoomModel): String {
    val parts = listOfNotNull(
        room.curves.size.takeIf { it > 0 }?.let { "$it curved" },
        room.niches.size.takeIf { it > 0 }?.let { "$it niche${if (it > 1) "s" else ""}" },
        room.walls.count { it.id.startsWith("glass-wall:") }.takeIf { it > 0 }?.let { "$it glass" },
    )
    return if (parts.isEmpty()) "" else " (${parts.joinToString(", ")})"
}

private fun wallMessage(room: RoomModel, wallId: String): String {
    val w = room.surface(wallId) ?: return ""
    val openings = room.openingsOn(w).size
    val extra = if (openings > 0) " · $openings opening${if (openings > 1) "s" else ""} kept clear" else ""
    room.nicheOn(wallId)?.let { n ->
        val shelves = if (n.shelfYs.isEmpty()) "" else " · ${n.shelfYs.size} shelf board${if (n.shelfYs.size > 1) "s" else ""} at " +
            n.shelfYs.joinToString(", ") { InstallPlanner.cm(it - room.floorY).toString() } + " cm"
        return "Niche ${InstallPlanner.cm(n.width)} × ${InstallPlanner.cm(n.topY - n.bottomY)} cm, ${InstallPlanner.cm(n.depth)} cm deep$shelves."
    }
    val kind = if (w.id.startsWith("glass-wall:")) "Glass wall" else "Wall"
    val trimmed = if (w.insetStart + w.insetEnd > 0f) " · rounded corner, ${InstallPlanner.cm(w.usableWidth)} cm flat" else ""
    return "$kind ${InstallPlanner.cm(w.width)} × ${InstallPlanner.cm(w.height)} cm$trimmed$extra. Switch to Design to add units."
}
