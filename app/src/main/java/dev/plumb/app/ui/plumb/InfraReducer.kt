package dev.plumb.app.ui.plumb

import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.infra.ClearClaim
import dev.plumb.app.domain.infra.Fixture
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.infra.InfraInference
import dev.plumb.app.domain.infra.InferredZone
import dev.plumb.app.domain.infra.WallInfo
import dev.plumb.app.domain.infra.WallRect
import dev.plumb.app.domain.infra.ZoneRules
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.WallPoint

/*
 * Infrastructure rules of the reducer: fittings, "nothing here" claims and the guessed zones.
 * Kept apart from PlumbUiState.kt so each file stays readable; all functions are pure.
 */

internal fun reduceInfra(state: PlumbUiState, event: PlumbEvent): PlumbUiState? = when (event) {
    is PlumbEvent.PickFixture -> state.withoutTools().copy(
        fixtureTool = event.kind, mode = Mode.DESIGN,
        message = "Tap the ${event.kind.label.lowercase()} on the wall. Tap more of them, or pick another tool when done.",
    )

    PlumbEvent.RemoveLastFixture -> {
        val last = state.fixtures.lastOrNull()
        if (last == null) state.copy(message = "No fittings marked yet.")
        else deriveInfra(state.copy(fixtures = state.fixtures.dropLast(1), infraHistory = state.infraHistory - last.id, message = "Removed the ${last.kind.label.lowercase()}."))
    }

    PlumbEvent.RemoveLastNote -> {
        val last = state.claims.lastOrNull()
        if (last == null) state.copy(message = "No notes to take back.")
        else {
            val next = deriveInfra(state.copy(claims = state.claims.dropLast(1), infraHistory = state.infraHistory - last.id))
            next.copy(message = "Took back the note \"no ${kindsText(last.kinds)}\". Guesses on that wall: ${next.zones.count { it.wallId == last.wallId }}.")
        }
    }

    is PlumbEvent.MarkClear -> state.withoutTools().copy(
        clearTool = event.kinds, mode = Mode.DESIGN,
        message = "Tap one corner of the area with no ${kindsText(event.kinds)}, then the opposite corner.",
    )

    is PlumbEvent.DeclareWallClear -> {
        val wall = state.room.surface(event.wallId ?: state.selectedWallId)
        if (wall == null) state.copy(message = "Tap the wall you mean first.")
        else addClaim(state, wall, WallRect(-wall.width / 2f, wall.width / 2f, 0f, wallHeight(wall, state.room)), event.kinds)
    }

    PlumbEvent.ClearInfrastructure -> deriveInfra(
        state.withoutTools().copy(fixtures = emptyList(), parkedFixtures = emptyList(), claims = emptyList(), parkedClaims = emptyList(), message = "Fittings and notes cleared."),
    )

    is PlumbEvent.SetZoneRules -> {
        val rules = ZoneRules.byId(event.id)
        deriveInfra(state.copy(zoneRules = rules, message = "Guessing with ${rules.label} installation zones."))
    }

    is PlumbEvent.ShowGuesses -> state.copy(showGuesses = event.show)

    else -> null
}

/** The wall-tap handler for the two infrastructure tools; null when neither is active. */
internal fun tapInfra(state: PlumbUiState, wall: Surface, hit: Vec3): PlumbUiState? {
    if (state.mode != Mode.DESIGN) return null
    val p = WallPoint(LayoutEngine.snap(wall.along(hit)), LayoutEngine.snap(hit.y - state.room.floorY))
    state.fixtureTool?.let { kind ->
        val f = Fixture("F${state.nextFixtureNumber}", kind, wall.id, p)
        val next = deriveInfra(state.copy(fixtures = state.fixtures + f, nextFixtureNumber = state.nextFixtureNumber + 1, selectedWallId = wall.id, infraHistory = state.infraHistory + f.id))
        val added = next.zones.count { it.wallId == wall.id }
        return next.copy(message = "${kind.label} marked at ${cm(p.height)} cm. $added guessed zone(s) on this wall. Tap another, or pick a different tool.")
    }
    val kinds = state.clearTool ?: return null
    val start = state.pendingClearStart
    if (start == null || start.first != wall.id) {
        return state.copy(selectedWallId = wall.id, pendingClearStart = wall.id to p, message = "Now tap the opposite corner.")
    }
    val a = start.second
    val rect = WallRect(minOf(a.offset, p.offset), maxOf(a.offset, p.offset), minOf(a.height, p.height), maxOf(a.height, p.height))
    if (rect.isEmpty) return state.copy(message = "Too small. Tap a corner further away.")
    return addClaim(state.copy(pendingClearStart = null), wall, rect, kinds)
}

private fun addClaim(state: PlumbUiState, wall: Surface, rect: WallRect, kinds: Set<ServiceKind>): PlumbUiState {
    val claim = ClearClaim("C${state.nextClaimNumber}", wall.id, rect, kinds)
    val before = state.zones.count { it.wallId == wall.id }
    val next = deriveInfra(state.copy(claims = state.claims + claim, nextClaimNumber = state.nextClaimNumber + 1, selectedWallId = wall.id, infraHistory = state.infraHistory + claim.id))
    val after = next.zones.count { it.wallId == wall.id }
    return next.copy(
        message = "Noted: no ${kindsText(kinds)} in ${cm(rect.width)} × ${cm(rect.height)} cm here. " +
            "Guesses on this wall: $before → $after. Traced pipes and cables are kept.",
    )
}

/** Recomputes the guessed zones. Called from derive() so they follow every room update. */
internal fun deriveInfra(state: PlumbUiState): PlumbUiState =
    state.copy(zones = InfraInference.infer(wallInfos(state.room), state.fixtures, state.claims, state.zoneRules))

internal fun wallInfos(room: RoomModel): List<WallInfo> = room.walls.map { w ->
    WallInfo(
        id = w.id, start = -w.width / 2f, end = w.width / 2f, height = wallHeight(w, room),
        openings = room.openingsOn(w).map { WallRect(it.start, it.end, it.bottomY - room.floorY, it.topY - room.floorY) },
    )
}

private fun wallHeight(w: Surface, room: RoomModel): Float = (w.topY - room.floorY).coerceAtLeast(0.5f)

/** Every wall tool off, so exactly one tool answers the next tap. */
internal fun PlumbUiState.withoutTools(): PlumbUiState = copy(
    selectedItemId = null, serviceTool = null, pendingServiceStart = null,
    fixtureTool = null, clearTool = null, pendingClearStart = null,
    wallTool = false, firstCorner = null, lastCorner = null, cornerChain = 0,
)

internal fun kindsText(kinds: Set<ServiceKind>): String = when {
    kinds.size > 1 -> "pipes or cables"
    ServiceKind.WATER in kinds -> "pipes"
    else -> "cables"
}

/** Short description of what is guessed on [wallId], for messages and the assistant. */
internal fun zoneSummary(zones: List<InferredZone>, wallId: String?): String {
    val here = zones.filter { it.wallId == wallId }
    if (here.isEmpty()) return "No guesses on this wall. That does not mean it is empty."
    val power = here.count { it.kind == ServiceKind.POWER }
    val water = here.count { it.kind == ServiceKind.WATER }
    return listOfNotNull(
        power.takeIf { it > 0 }?.let { "$it cable zone(s)" },
        water.takeIf { it > 0 }?.let { "$it pipe zone(s)" },
    ).joinToString(" and ") + " guessed on this wall."
}

private fun cm(m: Float) = (m * 100f).toInt()

