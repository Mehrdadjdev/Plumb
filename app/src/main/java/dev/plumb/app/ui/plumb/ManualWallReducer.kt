package dev.plumb.app.ui.plumb

import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.install.InstallPlanner
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.domain.room.ManualWall
import dev.plumb.app.domain.room.horizontalDistance

/** Target id of the invisible floor the "draw walls" tool taps on. */
const val FLOOR_PAD_ID = "__floor-pad"

/**
 * Hand-marked walls: the fallback when the headset gives no room data, or misses a wall.
 * The user taps the floor at each corner; each pair of corners becomes a wall.
 */
internal fun reduceManualWalls(state: PlumbUiState, event: PlumbEvent): PlumbUiState? = when (event) {
    is PlumbEvent.DrawWalls ->
        if (event.on) {
            state.withoutTools().copy(
                wallTool = true, firstCorner = null, lastCorner = null, cornerChain = 0,
                message = "Draw walls: tap the floor where a wall meets it, at a corner. Then tap the next corner along the wall. " +
                    "Tap the first corner again (or press Close room) to finish.",
            )
        } else {
            state.copy(wallTool = false, firstCorner = null, lastCorner = null, cornerChain = 0, message = drawnSummary(state))
        }

    PlumbEvent.CloseRoom -> {
        val first = state.firstCorner
        val last = state.lastCorner
        if (first == null || last == null || state.cornerChain < 2) state.copy(message = "Mark at least three corners first.")
        else closeRoom(state, first, last)
    }

    PlumbEvent.UndoManualWall -> {
        val last = state.manualWalls.lastOrNull()
        when {
            last == null -> state.copy(message = "No hand-drawn walls to remove.")
            else -> {
                val chain = (state.cornerChain - 1).coerceAtLeast(0)
                state.copy(
                    manualWalls = state.manualWalls.dropLast(1),
                    lastCorner = if (state.wallTool && state.lastCorner != null) last.a else state.lastCorner,
                    cornerChain = chain,
                    message = "Removed the last hand-drawn wall.",
                )
            }
        }
    }

    PlumbEvent.ClearManualWalls -> state.copy(
        manualWalls = emptyList(), firstCorner = null, lastCorner = null, cornerChain = 0,
        message = "Hand-drawn walls removed.",
    )

    is PlumbEvent.LaunchFloor -> state.copy(launchFloor = event.at)

    is PlumbEvent.NudgeFloor -> {
        val d = event.deltaM
        fun Vec3.up() = Vec3(x, y + d, z)
        val next = state.copy(
            floorNudge = state.floorNudge + d,
            manualWalls = state.manualWalls.map { it.copy(a = it.a.up(), b = it.b.up()) },
            firstCorner = state.firstCorner?.up(), lastCorner = state.lastCorner?.up(),
        )
        next.copy(message = "Drawing floor ${if (next.floorNudge >= 0f) "+" else ""}${InstallPlanner.cm(next.floorNudge)} cm. Line the floor tint up with the real floor.")
    }

    else -> null
}

/** Floor height for drawing: the scanned (or hand-made) floor, else the floor under the user at launch. */
val PlumbUiState.drawFloorY: Float
    get() {
        // A scanned floor wins; the hand-made floor follows the walls, so it doesn't count.
        val scanned = room.surfaces.filter { it.kind == SurfaceKind.FLOOR && !ManualWall.isManual(it.id) }
        val base = if (scanned.isNotEmpty()) scanned.minOf { it.center.y } else launchFloor?.y ?: 0f
        return base + floorNudge
    }

internal fun tapFloor(state: PlumbUiState, hit: Vec3): PlumbUiState {
    if (!state.wallTool) return state
    val p = Vec3(hit.x, state.drawFloorY, hit.z)
    val first = state.firstCorner
    val last = state.lastCorner
    return when {
        first == null || last == null -> state.copy(
            firstCorner = p, lastCorner = p, cornerChain = 0,
            message = "First corner marked. Now tap the next corner along the wall.",
        )
        state.cornerChain >= 2 && horizontalDistance(p, first) < ManualWall.SNAP_M -> closeRoom(state, first, last)
        horizontalDistance(p, last) < ManualWall.MIN_LENGTH_M -> state.copy(message = "That's too close to the last corner. Tap further along the wall.")
        else -> {
            val wall = ManualWall("${ManualWall.ID_PREFIX}${state.nextManualWallNumber}", last, p, ManualWall.DEFAULT_HEIGHT_M)
            state.copy(
                manualWalls = state.manualWalls + wall, nextManualWallNumber = state.nextManualWallNumber + 1,
                lastCorner = p, cornerChain = state.cornerChain + 1,
                message = "Wall ${state.manualWalls.size + 1}: ${InstallPlanner.cm(wall.length)} cm. Tap the next corner" +
                    (if (state.cornerChain >= 1) ", tap the first corner again, or press Close room." else "."),
            )
        }
    }
}

private fun closeRoom(state: PlumbUiState, first: Vec3, last: Vec3): PlumbUiState {
    val wall = ManualWall("${ManualWall.ID_PREFIX}${state.nextManualWallNumber}", last, first, ManualWall.DEFAULT_HEIGHT_M)
    val next = state.copy(
        manualWalls = state.manualWalls + wall, nextManualWallNumber = state.nextManualWallNumber + 1,
        wallTool = false, firstCorner = null, lastCorner = null, cornerChain = 0,
    )
    return next.copy(message = "Room closed. ${drawnSummary(next)} Tap a wall to work on it.")
}

private fun drawnSummary(state: PlumbUiState): String {
    val n = state.manualWalls.size
    if (n == 0) return "No walls drawn."
    val run = state.manualWalls.sumOf { it.length.toDouble() }.toFloat()
    return "$n hand-drawn wall(s), ${InstallPlanner.cm(run)} cm in all, ${InstallPlanner.cm(ManualWall.DEFAULT_HEIGHT_M)} cm high. " +
        "They are measured by your taps, not scanned: check them against the real walls."
}
