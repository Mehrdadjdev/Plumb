package dev.plumb.app.ui.plumb

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.domain.ScanFixture
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.SavedLayout
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.domain.room.ManualRoom
import dev.plumb.app.domain.room.ManualWall
import dev.plumb.app.domain.room.RoomBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ManualWallsTest {
    private val start = PlumbUiState(catalog = LocalCatalogRepository().items)
    private fun PlumbUiState.then(vararg events: PlumbEvent) = events.fold(this) { s, e -> reduce(s, e) }
    private fun floor(x: Float, z: Float) = PlumbEvent.TapWall(FLOOR_PAD_ID, Vec3(x, 0.41f, z))

    /** What the ViewModel does: scanned planes (none here) plus the hand-drawn walls. */
    private fun PlumbUiState.withRoom(viewer: Vec3 = Vec3(0f, 0.4f, 0f)): PlumbUiState =
        reduce(this, PlumbEvent.RoomUpdated(RoomBuilder.build(ManualRoom.planes(manualWalls, emptyList()), emptyList(), listOf(viewer))))

    // A 4 m × 3 m room around the user, floor at y = 0.40 (where the emulator's tracking floor is).
    private val drawn = start.then(
        PlumbEvent.LaunchFloor(Vec3(0f, 0.4f, 0f)), PlumbEvent.DrawWalls(true),
        floor(-2f, -1.5f), floor(2f, -1.5f), floor(2f, 1.5f), floor(-2f, 1.5f),
        floor(-1.9f, -1.45f), // back near the first corner: closes the room
    )

    @Test
    fun fourCornersAndATapOnTheFirstMakeAClosedRoom() {
        assertEquals(4, drawn.manualWalls.size)
        assertFalse("closing ends the tool", drawn.wallTool)
        assertEquals(listOf(4f, 3f, 4f, 3f), drawn.manualWalls.map { (it.length * 100).toInt() / 100f })
        assertTrue("taps use the floor height, not the tap's", drawn.manualWalls.all { abs(it.a.y - 0.4f) < 1e-4f })
        assertTrue(drawn.message.startsWith("Room closed"))
    }

    @Test
    fun handDrawnWallsBecomeOrdinaryWallsFacingTheUser() {
        val s = drawn.withRoom()
        assertEquals(4, s.room.walls.size)
        assertTrue(s.room.walls.all { ManualWall.isManual(it.id) && it.kind == SurfaceKind.WALL })
        assertEquals(0.4f, s.room.floorY, 1e-3f)
        assertEquals(ManualWall.DEFAULT_HEIGHT_M, s.room.walls.first().height, 1e-3f)
        s.room.walls.forEach { w ->
            // The user stands at the origin: every wall's normal points back at them.
            val toUser = Vec3(-w.center.x, 0f, -w.center.z)
            assertTrue("wall ${w.id} faces away", w.normal.x * toUser.x + w.normal.z * toUser.z > 0f)
        }
    }

    @Test
    fun designWorksOnAHandDrawnWall() {
        val s = drawn.withRoom().then(PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.PickItem("wall60"))
        val back = s.room.walls.first { abs(it.center.z + 1.5f) < 0.01f }
        val placed = s.then(PlumbEvent.TapWall(back.id, Vec3(0f, 1.9f, -1.5f)))
        assertEquals(back.id, placed.units.single().wallId)
        assertTrue(placed.plan.drills.isNotEmpty())
    }

    @Test
    fun closingTapThatLandsOnTheFirstWallStillClosesTheRoom() {
        // On the headset the first corner sits at the base of the first wall, so the tap hits that wall.
        val s = start.then(
            PlumbEvent.LaunchFloor(Vec3(0f, 0.4f, 0f)), PlumbEvent.DrawWalls(true),
            floor(-2f, -1.5f), floor(2f, -1.5f), floor(2f, 1.5f), floor(-2f, 1.5f),
        ).withRoom()
        val closed = s.then(PlumbEvent.TapWall(s.manualWalls.first().id, Vec3(-1.95f, 0.42f, -1.5f)))
        assertEquals(4, closed.manualWalls.size)
        assertFalse(closed.wallTool)
    }

    @Test
    fun undoAndTooShortTaps() {
        val s = start.then(PlumbEvent.LaunchFloor(Vec3(0f, 0.4f, 0f)), PlumbEvent.DrawWalls(true), floor(0f, 0f), floor(0.1f, 0f))
        assertTrue("a 10 cm wall is a slip, not a wall", s.manualWalls.isEmpty())
        val two = s.then(floor(2f, 0f), floor(2f, 2f))
        assertEquals(2, two.manualWalls.size)
        val undone = two.then(PlumbEvent.UndoManualWall)
        assertEquals(1, undone.manualWalls.size)
        assertEquals("drawing continues from the corner before", Vec3(2f, 0.4f, 0f), undone.lastCorner)
        assertNull(two.then(PlumbEvent.CloseRoom).firstCorner)
    }

    @Test
    fun handDrawnWallsAndTheirCabinetsSurviveARestart() {
        val placed = drawn.withRoom().then(PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.PickItem("wall60"))
            .let { s -> s.then(PlumbEvent.TapWall(s.room.walls.first { abs(it.center.z + 1.5f) < 0.01f }.id, Vec3(0f, 1.9f, -1.5f))) }
        val saved = SavedLayout.decode(placed.toSaved().encode())!!
        assertEquals(4, saved.manualWalls.size)
        assertEquals(placed.nextManualWallNumber, saved.nextManualWallNumber)
        // Next launch: the ViewModel puts the walls back first, then restores the layout onto them.
        val relaunched = start.copy(manualWalls = saved.manualWalls, nextManualWallNumber = saved.nextManualWallNumber).withRoom()
            .then(PlumbEvent.RestoreLayout(saved))
        assertEquals(placed.units.single().wallId, relaunched.units.single().wallId)
        // Old saves (no "h" lines) still read.
        assertNotNull(SavedLayout.decode("plumb-layout|1|1|1\n"))
    }

    @Test
    fun autoFillAndGuessesWorkOnAHandDrawnWall() {
        val s = drawn.withRoom()
        val back = s.room.walls.first { abs(it.center.z + 1.5f) < 0.01f }
        val filled = s.then(PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.TapWall(back.id, back.center), PlumbEvent.AutoFillWall)
        assertTrue("auto-fill places units on a 4 m hand-drawn wall", filled.units.size >= 4)
        assertTrue(filled.units.all { it.wallId == back.id })
        val withSocket = filled.then(PlumbEvent.PickFixture(FixtureKind.SOCKET), PlumbEvent.TapWall(back.id, Vec3(1.5f, 0.7f, -1.5f)))
        assertTrue("a socket on a hand-drawn wall makes guessed zones", withSocket.zones.isNotEmpty())
    }

    @Test
    fun floorNudgeMovesTheDrawingFloorAndTheWalls() {
        val s = drawn.withRoom().then(PlumbEvent.NudgeFloor(-0.05f), PlumbEvent.NudgeFloor(-0.05f))
        assertEquals(-0.1f, s.floorNudge, 1e-4f)
        assertTrue(s.manualWalls.all { abs(it.a.y - 0.3f) < 1e-4f && abs(it.b.y - 0.3f) < 1e-4f })
        assertEquals("before the room is rebuilt the drawing floor already follows the nudge", 0.3f, s.drawFloorY, 1e-4f)
        assertEquals(0.3f, s.withRoom().room.floorY, 1e-3f)
    }

    @Test
    fun handDrawnWallsAloneAreNotWorkThatReplacesAPendingRestore() {
        // The ViewModel puts saved walls back at startup; only placed work may supersede the saved layout.
        val wallsOnly = start.copy(manualWalls = drawn.manualWalls).toSaved()
        assertFalse(wallsOnly.isEmpty)
        assertFalse(wallsOnly.hasWork)
        assertTrue(drawn.withRoom().then(PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.PickItem("wall60"))
            .let { s -> s.then(PlumbEvent.TapWall(s.room.walls.first().id, s.room.walls.first().center)) }.toSaved().hasWork)
    }

    /**
     * A headset may report the room a few planes at a time. Units must stay on their wall as more
     * of the room arrives, and nothing may break while the room is still incomplete.
     */
    @Test
    fun aRoomThatArrivesPieceByPieceKeepsTheLayout() {
        val planes = ScanFixture.apartment.planes
        val viewer = listOf(Vec3(0f, 1.2f, 0f))
        val steps = listOf(4, planes.size / 3, 2 * planes.size / 3, planes.size)
        var s = start.then(PlumbEvent.SetMode(Mode.DESIGN))
        var unitWall: String? = null
        steps.forEach { n ->
            s = reduce(s, PlumbEvent.RoomUpdated(RoomBuilder.build(planes.take(n), emptyList(), viewer)))
            if (unitWall == null && s.room.walls.isNotEmpty()) {
                val w = s.room.walls.first()
                s = s.then(PlumbEvent.PickItem("wall60"), PlumbEvent.TapWall(w.id, w.center))
                unitWall = s.units.singleOrNull()?.wallId
            }
        }
        assertNotNull("a unit was placed on an early wall", unitWall)
        assertEquals(unitWall, s.units.single().wallId)
        assertTrue(s.parkedUnits.isEmpty())
    }
}
