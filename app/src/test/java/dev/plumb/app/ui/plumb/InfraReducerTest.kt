package dev.plumb.app.ui.plumb

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.layout.Conflict
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.SavedLayout
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.room.SurfaceFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InfraReducerTest {
    private fun wall(id: String, x: Float) = RawPlane(id, "WALL", PlaneFacing.VERTICAL, Vec3(x, 1.5f, -3f), Quat.IDENTITY, listOf(
        Vec3(-2f, -1.5f, 0f), Vec3(2f, -1.5f, 0f), Vec3(2f, 1.5f, 0f), Vec3(-2f, 1.5f, 0f),
    ))
    private val room = RoomModel(SurfaceFactory.build(listOf(wall("back", 0f))))
    private val start = PlumbUiState(catalog = LocalCatalogRepository().items)
    private fun PlumbUiState.then(vararg events: PlumbEvent) = events.fold(this) { s, e -> reduce(s, e) }

    @Test
    fun markingASwitchProducesGuessedCableZones() {
        val s = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.PickFixture(FixtureKind.SWITCH),
            PlumbEvent.TapWall("back", Vec3(1.2f, 1.05f, -3f)),
        )
        assertEquals(1, s.fixtures.size)
        assertEquals(FixtureKind.SWITCH, s.fixtures[0].kind)
        assertTrue(s.zones.isNotEmpty())
        assertTrue(s.zones.all { it.kind == ServiceKind.POWER && it.wallId == "back" })
        // The tool stays active so several sockets can be tapped in a row.
        assertEquals(FixtureKind.SWITCH, s.fixtureTool)
    }

    @Test
    fun aCabinetHungOverAGuessedCableIsFlaggedButNotAsAMeasuredHazard() {
        val s = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.PickFixture(FixtureKind.SWITCH),
            // Directly below the cabinet's left fixing hole (holes sit 5 cm in from each side).
            PlumbEvent.TapWall("back", Vec3(-0.25f, 1.05f, -3f)),
            PlumbEvent.PickItem("wall60"),
            PlumbEvent.TapWall("back", Vec3(0f, 1.9f, -3f)),
        )
        val unit = s.units.single()
        assertTrue(s.conflictsFor(unit.id).any { it is Conflict.InGuessedZone })
        assertTrue(s.conflictsFor(unit.id).none { it is Conflict.NearService })
        assertTrue(s.plan.drills.any { it.suspicious })
        assertTrue(s.plan.steps.any { it.detail.contains("guessed power cable zone") })
    }

    @Test
    fun drillWarningsFollowFittingsAndNotesImmediately() {
        // Cabinet first, fitting second: the warning must appear without any further event.
        val hung = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.PickItem("wall60"),
            PlumbEvent.TapWall("back", Vec3(0f, 1.9f, -3f)),
            PlumbEvent.PickFixture(FixtureKind.SWITCH),
            PlumbEvent.TapWall("back", Vec3(-0.25f, 1.05f, -3f)),
        )
        val unit = hung.units.single()
        assertTrue(hung.conflictsFor(unit.id).any { it is Conflict.InGuessedZone })
        assertTrue(hung.plan.drills.any { it.suspicious })
        // Then "no cables in this wall": the warning must go at once.
        val cleared = reduce(hung, PlumbEvent.DeclareWallClear(setOf(ServiceKind.POWER), "back"))
        assertTrue(cleared.conflictsFor(unit.id).none { it is Conflict.InGuessedZone })
        assertTrue(cleared.plan.drills.none { it.suspicious })
        // Undoing the fitting is just as immediate.
        val undone = reduce(hung, PlumbEvent.RemoveLastFixture)
        assertTrue(undone.conflictsFor(unit.id).none { it is Conflict.InGuessedZone })
    }

    @Test
    fun sayingTheWallHasNoCablesRemovesTheGuessesButKeepsTracedOnes() {
        val s = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.PickFixture(FixtureKind.SWITCH),
            PlumbEvent.TapWall("back", Vec3(1.2f, 1.05f, -3f)),
            PlumbEvent.PickService(ServiceKind.POWER),
            PlumbEvent.TapWall("back", Vec3(-1f, 0.5f, -3f)), PlumbEvent.TapWall("back", Vec3(-1f, 2.0f, -3f)),
            PlumbEvent.DeclareWallClear(setOf(ServiceKind.POWER), "back"),
        )
        assertTrue(s.zones.isEmpty())
        assertEquals(1, s.services.size)
        assertEquals(1, s.claims.size)
    }

    @Test
    fun twoTapsMarkAPartialClearArea() {
        val s = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.PickFixture(FixtureKind.SINK),
            PlumbEvent.TapWall("back", Vec3(0.5f, 0.85f, -3f)),
            PlumbEvent.MarkClear(setOf(ServiceKind.WATER)),
            PlumbEvent.TapWall("back", Vec3(-2f, 0f, -3f)), PlumbEvent.TapWall("back", Vec3(0f, 1f, -3f)),
        )
        assertEquals(1, s.claims.size)
        assertNull(s.pendingClearStart)
        assertTrue(s.zones.none { it.rect.start < -0.05f && it.rect.end <= 0f })
        assertTrue(s.zones.isNotEmpty())
    }

    @Test
    fun fittingsFollowARescannedWallButNotesWaitForTheirOwnWall() {
        val marked = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.PickFixture(FixtureKind.SOCKET),
            PlumbEvent.TapWall("back", Vec3(0f, 0.3f, -3f)),
            PlumbEvent.DeclareWallClear(setOf(ServiceKind.WATER), "back"),
            PlumbEvent.SetZoneRules("bs7671"),
        )
        val saved = SavedLayout.decode(marked.toSaved().encode())!!
        assertEquals(1, saved.fixtures.size)
        assertEquals(1, saved.claims.size)
        assertEquals("bs7671", saved.zoneRulesId)

        val relocalised = RoomModel(SurfaceFactory.build(listOf(wall("back-new", 0f))))
        val restored = start.then(PlumbEvent.RoomUpdated(relocalised), PlumbEvent.RestoreLayout(saved))
        assertEquals("back-new", restored.fixtures.single().wallId)
        // A same-size wall may be the opposite wall: a note that removes guesses must not move there.
        assertTrue(restored.claims.isEmpty())
        assertEquals("back", restored.parkedClaims.single().wallId)
        // Saved again, the note is kept for when its wall comes back.
        assertEquals(1, SavedLayout.decode(restored.toSaved().encode())!!.claims.size)
        assertEquals("bs7671", restored.zoneRules.id)
        assertTrue(restored.zones.isNotEmpty())
    }

    @Test
    fun pickingAnotherToolTurnsTheFixtureToolOff() {
        val s = start.then(PlumbEvent.RoomUpdated(room), PlumbEvent.PickFixture(FixtureKind.SOCKET), PlumbEvent.PickItem("wall60"))
        assertNull(s.fixtureTool)
        assertEquals("wall60", s.selectedItemId)
        val t = s.then(PlumbEvent.MarkClear(setOf(ServiceKind.POWER)))
        assertNull(t.selectedItemId)
        assertEquals(setOf(ServiceKind.POWER), t.clearTool)
    }
}
