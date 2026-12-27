package dev.plumb.app.ui.plumb

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.data.room.ScanStatus
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.room.SurfaceFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlumbReducerTest {
    private val room = RoomModel(SurfaceFactory.build(listOf(
        RawPlane("back", "WALL", PlaneFacing.VERTICAL, Vec3(0f, 1.5f, -3f), Quat.IDENTITY, listOf(
            Vec3(-2f, -1.5f, 0f), Vec3(2f, -1.5f, 0f), Vec3(2f, 1.5f, 0f), Vec3(-2f, 1.5f, 0f),
        )),
    )))
    private val start = PlumbUiState(catalog = LocalCatalogRepository().items, selectedItemId = "wall60")

    private fun PlumbUiState.then(vararg events: PlumbEvent) = events.fold(this) { s, e -> reduce(s, e) }

    @Test fun permissionDeniedAsksAgain() {
        val s = start.then(PlumbEvent.PermissionResult(false))
        assertEquals(ScanStatus.NEEDS_PERMISSION, s.scanStatus)
        assertEquals(ScanStatus.SCANNING, s.then(PlumbEvent.PermissionResult(true)).scanStatus)
    }

    @Test fun tapInScanModeSelectsWallOnly() {
        val s = start.then(PlumbEvent.RoomUpdated(room), PlumbEvent.TapWall("back", Vec3(0f, 2f, -3f)))
        assertEquals("back", s.selectedWallId)
        assertTrue(s.units.isEmpty())
    }

    @Test fun designTapPlacesSelectedItemAndBuildsPlan() {
        val s = start.then(
            PlumbEvent.RoomUpdated(room),
            PlumbEvent.SetMode(Mode.DESIGN),
            PlumbEvent.TapWall("back", Vec3(-1f, 2f, -3f)),
            PlumbEvent.TapWall("back", Vec3(-0.8f, 2f, -3f)),
        )
        assertEquals(2, s.units.size)
        assertTrue("auto-slide avoids overlap", s.conflicts.isEmpty())
        assertEquals("U2", s.selectedUnitId)
        assertEquals(1, s.bom.size)
        assertEquals(2 * 95, s.totalEur)
        assertTrue(s.plan.steps.isNotEmpty())
    }

    @Test fun editAndDeleteSelectedUnit() {
        var s = start.then(PlumbEvent.RoomUpdated(room), PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.TapWall("back", Vec3(0f, 2f, -3f)))
        val before = s.selectedUnit!!.offset
        s = s.then(PlumbEvent.Nudge(0.05f), PlumbEvent.Raise(0.05f))
        assertEquals(before + 0.05f, s.selectedUnit!!.offset, 1e-4f)
        assertEquals(1.50f, s.selectedUnit!!.bottom, 1e-4f)
        s = s.then(PlumbEvent.DeleteSelected)
        assertTrue(s.units.isEmpty())
        assertNull(s.selectedUnitId)
    }

    @Test fun installStepsAdvanceAndReset() {
        var s = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.SetMode(Mode.DESIGN),
            PlumbEvent.TapWall("back", Vec3(0f, 2f, -3f)), PlumbEvent.SetMode(Mode.INSTALL),
        )
        val total = s.plan.steps.size
        repeat(total) { s = s.then(PlumbEvent.CompleteStep) }
        assertEquals(total, s.doneSteps.size)
        assertTrue(s.message.startsWith("All"))
        s = s.then(PlumbEvent.ResetSteps)
        assertEquals(0, s.currentStep)
        assertTrue(s.doneSteps.isEmpty())
    }

    @Test fun aTransientTrackingDropParksTheLayoutInsteadOfPinningAGhostWall() {
        val s = start.then(PlumbEvent.RoomUpdated(room), PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.TapWall("back", Vec3(0f, 2f, -3f)))
        val after = s.then(PlumbEvent.RoomUpdated(RoomModel.EMPTY))
        // The vanished wall is not kept on screen (that was the "wall in the middle of the room" bug)...
        assertTrue(after.room.surface("back") == null)
        assertTrue(after.units.isEmpty())
        // ...but the unit is not lost: it is parked, saved, and comes back with the wall.
        assertEquals(1, after.parkedUnits.size)
        assertEquals(1, after.toSaved().units.size)
        val back = after.then(PlumbEvent.RoomUpdated(room))
        assertEquals(1, back.units.size)
        assertEquals("back", back.units.single().wallId)
    }

    @Test fun tracingAServiceFlagsTheUnitAboveIt() {
        val s = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.SetMode(Mode.DESIGN),
            PlumbEvent.TapWall("back", Vec3(0f, 2f, -3f)),                 // wall cabinet, holes at 2.10 m
            PlumbEvent.PickService(ServiceKind.WATER),
            PlumbEvent.TapWall("back", Vec3(-1.5f, 2.05f, -3f)),
        )
        assertTrue(s.pendingServiceStart != null)
        val done = s.then(PlumbEvent.TapWall("back", Vec3(1.5f, 2.07f, -3f)))  // snaps horizontal
        assertEquals(1, done.services.size)
        assertEquals(done.services.single().a.height, done.services.single().b.height, 1e-4f)
        assertTrue(done.conflicts.any { it is dev.plumb.app.domain.layout.Conflict.NearService })
        assertEquals(1, done.units.size)                                     // service taps place no units
        val cleared = done.then(PlumbEvent.ClearServices)
        assertTrue(cleared.conflicts.isEmpty())
    }

    @Test fun savedLayoutRoundTripsAndRestores() {
        val built = start.then(
            PlumbEvent.RoomUpdated(room), PlumbEvent.SetMode(Mode.DESIGN),
            PlumbEvent.TapWall("back", Vec3(-1f, 2f, -3f)),
            PlumbEvent.PickService(ServiceKind.POWER),
            PlumbEvent.TapWall("back", Vec3(-1.5f, 1.2f, -3f)), PlumbEvent.TapWall("back", Vec3(1.5f, 1.2f, -3f)),
        )
        val text = built.toSaved().encode()
        val decoded = dev.plumb.app.domain.model.SavedLayout.decode(text)!!
        assertEquals(built.toSaved(), decoded)
        val fresh = start.then(PlumbEvent.RoomUpdated(room), PlumbEvent.RestoreLayout(decoded))
        assertEquals(built.units, fresh.units)
        assertEquals(built.services, fresh.services)
        assertEquals("U2", "U${fresh.nextUnitNumber}")
        // Units on walls that are gone are skipped; garbage input is ignored.
        val gone = start.then(PlumbEvent.RoomUpdated(RoomModel.EMPTY), PlumbEvent.RestoreLayout(decoded))
        assertTrue(gone.units.isEmpty())
        assertNull(dev.plumb.app.domain.model.SavedLayout.decode("nonsense"))
        assertNull(dev.plumb.app.domain.model.SavedLayout.decode("plumb-layout|1|2|1\nu|broken"))
    }

    @Test fun unusedWallsFollowTheScan() {
        val s = start.then(PlumbEvent.RoomUpdated(room), PlumbEvent.RoomUpdated(RoomModel.EMPTY))
        assertTrue(s.room.walls.isEmpty())
    }

    @Test fun changingModeDropsTheTraceTool() {
        var s = PlumbUiState(serviceTool = dev.plumb.app.domain.model.ServiceKind.WATER, mode = Mode.DESIGN)
        s = reduce(s, PlumbEvent.SetMode(Mode.INSTALL))
        s = reduce(s, PlumbEvent.SetMode(Mode.DESIGN))
        assertEquals(null, s.serviceTool)
        assertEquals(null, s.pendingServiceStart)
    }

    @Test fun soundCuesFollowUserActionsOnly() {
        val before = PlumbUiState()
        val placed = before.copy(units = listOf(dev.plumb.app.domain.layout.PlacedUnit("U1", LocalCatalogRepository().items.first(), "w", 0f, 0f)))
        assertEquals(SoundCue.PLACE, soundCueFor(before, placed, PlumbEvent.TapWall("w", Vec3(0f, 1f, 0f))))
        assertEquals(null, soundCueFor(before, placed, PlumbEvent.RestoreLayout(dev.plumb.app.domain.model.SavedLayout(emptyList(), emptyList(), 1, 1))))
        val conflicted = placed.copy(conflicts = listOf(dev.plumb.app.domain.layout.Conflict.HitsFurniture("U1", "f")))
        assertEquals(SoundCue.WARN, soundCueFor(placed, conflicted, PlumbEvent.Nudge(0.05f)))
        assertEquals(SoundCue.DONE, soundCueFor(before, placed, PlumbEvent.AutoFillWall))
        assertEquals(SoundCue.WARN, soundCueFor(before, before, PlumbEvent.AutoFillWall))
    }
}
