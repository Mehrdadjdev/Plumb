package dev.plumb.app.ui.plumb

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.data.room.AnchorSet
import dev.plumb.app.domain.ScanFixture
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.layout.Conflict
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.SavedLayout
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.domain.room.RoomBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "wall in the middle of the room" bug, replayed from the emulator on 27 Dec 2026:
 * tracking re-localised, every plane got a new id in a new frame, and the old wall with the
 * user's pipes stayed pinned at its old-frame position.
 */
class RelocalisationTest {
    private val catalog = LocalCatalogRepository().items
    private val oldId = "34efa5b3-2566-4acc-8000-0000000000b9"
    private val newRoom = RoomBuilder.build(ScanFixture.apartment.planes, ScanFixture.apartment.meshes, listOf(Vec3(0f, 1.6f, 0f)))
    private val newWallId = newRoom.walls.first { it.id.endsWith("0d3e") }.id
    /** The same physical wall in the old frame (rotated ~26°, as the earlier session reported it). */
    private val staleWall = Surface(oldId, SurfaceKind.WALL, Vec3(2.21f, 1.93f, 1.99f), Vec3(0.90f, 0f, -0.44f), Vec3(0f, 1f, 0f), Vec3(-0.44f, 0f, -0.90f), 4.44f, 3.09f)
    private val saved = checkNotNull(SavedLayout.decode(ScanFixture.text("/scan/layout-before-relocalisation.txt")))

    private fun stateBeforeResync(): PlumbUiState {
        val withStale = RoomModel(newRoom.surfaces + staleWall, newRoom.curves, newRoom.niches)
        val s0 = reduce(PlumbUiState(catalog = catalog), PlumbEvent.RoomUpdated(withStale))
        return reduce(s0, PlumbEvent.RestoreLayout(saved))
    }

    @Test fun staleWallDisappearsAndItsPipesMoveToTheSameWallUnderItsNewId() {
        val before = stateBeforeResync()
        assertEquals(5, before.services.count { it.wallId == oldId })
        val after = reduce(before, PlumbEvent.RoomUpdated(newRoom))
        assertTrue(after.room.surface(oldId) == null)
        assertTrue("nothing may point at the stale wall", after.units.none { it.wallId == oldId } && after.services.none { it.wallId == oldId })
        assertEquals(5, after.services.count { it.wallId == newWallId })
        // U31–U37 duplicated U38–U45: overlapping copies are skipped, the two that fit are kept.
        assertEquals(10, after.units.size)
        assertTrue(after.conflicts.none { it is Conflict.Overlaps })
        assertTrue(after.message, after.message.contains("moved 7"))
        assertTrue(after.parkedUnits.isEmpty() && after.parkedServices.isEmpty())
    }

    @Test fun itemsWithNoMatchingWallAreParkedAndStillSaved() {
        val unknown = SavedLayout.decode(
            "plumb-layout|1|5|3\nu|U1|base80|gone-wall|0.0|0.1\ns|S1|WATER|gone-wall|0.0|0.5|0.5|0.5\n",
        )!!
        val s0 = reduce(PlumbUiState(catalog = catalog), PlumbEvent.RoomUpdated(newRoom))
        val s1 = reduce(s0, PlumbEvent.RestoreLayout(unknown))
        assertTrue(s1.units.isEmpty() && s1.services.isEmpty())
        assertEquals(1, s1.parkedUnits.size)
        assertEquals(1, s1.parkedServices.size)
        val again = s1.toSaved()
        assertEquals(1, again.units.size)
        assertEquals(1, again.services.size)
    }

    @Test fun parkedItemsComeBackWhenTheirWallReturns() {
        val before = reduce(reduce(PlumbUiState(catalog = catalog), PlumbEvent.RoomUpdated(newRoom)), PlumbEvent.SetMode(Mode.DESIGN))
        val wall = newRoom.surface(newWallId)!!
        val placed = reduce(reduce(before, PlumbEvent.PickItem(catalog.first().id)), PlumbEvent.TapWall(wall.id, wall.center))
        assertEquals(1, placed.units.size)
        val lost = reduce(placed, PlumbEvent.RoomUpdated(RoomModel(newRoom.surfaces.filterNot { it.id == newWallId })))
        // Another wall of the same size does not exist, so the unit waits instead of jumping.
        assertTrue(lost.units.isEmpty())
        assertEquals(1, lost.parkedUnits.size)
        val back = reduce(lost, PlumbEvent.RoomUpdated(newRoom))
        assertEquals(1, back.units.size)
        assertEquals(newWallId, back.units.first().wallId)
    }

    @Test fun signaturesSurviveSaving() {
        val s = stateBeforeResync().toSaved()
        val decoded = SavedLayout.decode(s.encode())!!
        assertEquals(s.walls, decoded.walls)
        assertTrue(decoded.walls.containsKey(newWallId))
    }

    @Test fun snapshotReplacesAnchorsWhoseRemovalNeverArrived() {
        val set = AnchorSet<String> { it }
        set.upsert("old-a"); set.upsert("old-b"); set.upsert("new-a")
        assertEquals(listOf("new-a", "new-b"), set.replaceAll(listOf("new-a", "new-b")))
    }
}
