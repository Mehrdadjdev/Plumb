package dev.plumb.app.domain

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.install.InstallPlanner
import dev.plumb.app.domain.layout.Conflict
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.domain.layout.Mount
import dev.plumb.app.domain.model.HiddenService
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.WallPoint
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.room.SurfaceFactory
import dev.plumb.app.domain.model.SurfaceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class PlumbDomainTest {
    private val catalog = LocalCatalogRepository()
    private val wall60 = catalog.item("wall60")!!
    private val base80 = catalog.item("base80")!!
    private val shelf = catalog.item("shelf120")!!

    private fun near(expected: Float, actual: Float, tol: Float = 1e-3f) =
        assertTrue("expected $expected but was $actual", abs(expected - actual) <= tol)

    /** Plane in the XY local plane (normal local Z), as the emulator reports back walls. */
    private fun wallXY(id: String, center: Vec3, w: Float, h: Float, rot: Quat = Quat.IDENTITY, semantic: String = "WALL") =
        RawPlane(id, semantic, PlaneFacing.VERTICAL, center, rot, listOf(
            Vec3(-w / 2, -h / 2, 0f), Vec3(w / 2, -h / 2, 0f), Vec3(w / 2, h / 2, 0f), Vec3(-w / 2, h / 2, 0f),
        ))

    /** Plane in the YZ local plane (normal local X), as the emulator reports side walls. */
    private fun wallYZ(id: String, center: Vec3, w: Float, h: Float) =
        RawPlane(id, "WALL", PlaneFacing.VERTICAL, center, Quat.IDENTITY, listOf(
            Vec3(0f, -h / 2, -w / 2), Vec3(0f, h / 2, -w / 2), Vec3(0f, h / 2, w / 2), Vec3(0f, -h / 2, w / 2),
        ))

    private fun floor(y: Float) = RawPlane("floor", "FLOOR", PlaneFacing.HORIZONTAL_UP, Vec3(0f, y, -1.5f), Quat.IDENTITY, listOf(
        Vec3(-2f, 0f, -1.5f), Vec3(2f, 0f, -1.5f), Vec3(2f, 0f, 1.5f), Vec3(-2f, 0f, 1.5f),
    ))

    /** A 4 m back wall at z=-3 facing +Z, a side wall at x=-2, a window and floor at y=0.4. */
    private fun room(): RoomModel = RoomModel(SurfaceFactory.build(listOf(
        wallXY("back", Vec3(0f, 1.9f, -3f), 4f, 3f),
        wallYZ("side", Vec3(-2f, 1.9f, -1.5f), 3f, 3f),
        wallXY("win", Vec3(1.2f, 1.9f, -3f), 0.8f, 1.0f, semantic = "WINDOW"),
        floor(0.4f),
    )))

    @Test fun quaternionFromBasisRoundTrips() {
        val yaw = Math.toRadians(-154.2).toFloat()
        val q = Quat(0f, sin(yaw / 2), 0f, cos(yaw / 2))
        val r = q.rotate(Vec3.X); val u = q.rotate(Vec3.UP); val f = q.rotate(Vec3.Z)
        val back = Quat.fromBasis(r, u, f)
        val v = Vec3(0.3f, -0.2f, 0.9f)
        val a = q.rotate(v); val b = back.rotate(v)
        near(a.x, b.x); near(a.y, b.y); near(a.z, b.z)
    }

    @Test fun backWallNormalPointsIntoTheRoom() {
        val back = room().surface("back")!!
        assertEquals(SurfaceKind.WALL, back.kind)
        near(1f, back.normal.z); near(4f, back.width); near(3f, back.height)
        // right = up × normal → +X for a wall facing +Z
        near(1f, back.right.x)
    }

    @Test fun sideWallUsesZeroExtentAxisAsNormal() {
        val side = room().surface("side")!!
        near(1f, side.normal.x)          // faces the room interior at +X
        near(3f, side.width); near(3f, side.height)
    }

    @Test fun rotatedPlanesKeepALevelFrame() {
        val yaw = Math.toRadians(-154.2).toFloat()
        val q = Quat(0f, sin(yaw / 2), 0f, cos(yaw / 2))
        val s = SurfaceFactory.build(listOf(wallXY("w", Vec3(1f, 2f, 1f), 2f, 2f, q))).single()
        near(0f, s.normal.y); near(1f, s.up.y); near(0f, s.right dot s.normal)
    }

    @Test fun noisyLabelsAndSlivers() {
        assertEquals(SurfaceKind.OTHER, SurfaceFactory.kindOf("WALL", PlaneFacing.HORIZONTAL_UP))
        assertEquals(SurfaceKind.OTHER, SurfaceFactory.kindOf("CEILING", PlaneFacing.VERTICAL))
        assertEquals(SurfaceKind.FURNITURE, SurfaceFactory.kindOf("CABINET", PlaneFacing.VERTICAL))
        val tiny = SurfaceFactory.build(listOf(wallXY("tiny", Vec3(0f, 1f, -2f), 0.5f, 0.3f)))
        assertTrue(tiny.isEmpty())
    }

    @Test fun floorHeightComesFromFloorPlane() {
        near(0.4f, room().floorY)
        val noFloor = RoomModel(SurfaceFactory.build(listOf(wallXY("back", Vec3(0f, 1.9f, -3f), 4f, 3f))))
        near(0f, noFloor.floorY)
    }

    @Test fun windowProjectsOntoItsWall() {
        val r = room()
        val o = r.openingsOn(r.surface("back")!!).single()
        near(0.8f, o.start); near(1.6f, o.end)
    }

    @Test fun placementSnapsToGridAndStandardHeight() {
        val r = room(); val wall = r.surface("back")!!
        val u = LayoutEngine.place("U1", wall60, wall, Vec3(-1.0034f, 2.5f, -2.98f), r.floorY, emptyList())
        near(-1.0f, u.offset); near(1.45f, u.bottom)
        val s = LayoutEngine.place("U2", shelf, wall, Vec3(-0.5f, 1.64f, -2.98f), r.floorY, emptyList())
        near(1.22f, s.bottom) // 1.64 - 0.40 floor - 0.02 half thickness
    }

    @Test fun placementClampsInsideWall() {
        val r = room(); val wall = r.surface("back")!!
        val u = LayoutEngine.place("U1", base80, wall, Vec3(5f, 1f, -3f), r.floorY, emptyList())
        near(1.6f, u.offset)
    }

    @Test fun overlappingPlacementSlidesFlushToNearestSide() {
        val r = room(); val wall = r.surface("back")!!
        val a = LayoutEngine.place("U1", wall60, wall, Vec3(-1f, 2.5f, -3f), r.floorY, emptyList())
        val b = LayoutEngine.place("U2", wall60, wall, Vec3(-0.75f, 2.5f, -3f), r.floorY, listOf(a))
        near(a.right, b.left)
        assertTrue(LayoutEngine.conflicts(listOf(a, b), r).isEmpty())
    }

    @Test fun conflictsFlagWindowAndOffWall() {
        val r = room(); val wall = r.surface("back")!!
        val overWindow = LayoutEngine.place("U1", wall60, wall, Vec3(1.2f, 2.5f, -3f), r.floorY, emptyList())
        val c = LayoutEngine.conflicts(listOf(overWindow), r)
        assertTrue(c.any { it is Conflict.BlocksOpening && it.kind == SurfaceKind.WINDOW })
        val underWindow = overWindow.copy(bottom = 0.1f, item = base80) // base 0.1..0.9 above floor, window 1.4..2.4
        assertTrue(LayoutEngine.conflicts(listOf(underWindow), r).isEmpty())
    }

    @Test fun poseSitsOnWallFace() {
        val r = room(); val wall = r.surface("back")!!
        val u = LayoutEngine.place("U1", wall60, wall, Vec3(0f, 2.5f, -3f), r.floorY, emptyList())
        val p = LayoutEngine.pose(u, wall, r.floorY)
        near(-3f + 0.35f / 2 + LayoutEngine.WALL_GAP_M, p.center.z)
        near(0.4f + 1.45f + 0.35f, p.center.y)
    }

    @Test fun installPlanGroupsLineAndOrdersSteps() {
        val r = room(); val wall = r.surface("back")!!
        val a = LayoutEngine.place("U1", wall60, wall, Vec3(-1f, 2.5f, -3f), r.floorY, emptyList())
        val b = LayoutEngine.place("U2", wall60, wall, Vec3(-0.4f, 2.5f, -3f), r.floorY, listOf(a))
        val plan = InstallPlanner.plan(listOf(a, b))
        assertEquals(1, plan.lines.size)
        near(1.45f + 0.70f - InstallPlanner.TOP_INSET_M, plan.lines.single().height)
        assertEquals(4, plan.drills.size)
        assertTrue(plan.steps.first().title.startsWith("Mark level line"))
        assertEquals("Final check", plan.steps.last().title)
        val shelfUnit = LayoutEngine.place("U3", shelf, wall, Vec3(0.5f, 1.5f, -3f), r.floorY, emptyList())
        assertEquals(3, InstallPlanner.drillsFor(shelfUnit).size) // > 1 m shelf gets a middle bracket
        assertEquals(Mount.FREE, shelfUnit.item.mount)
    }

    @Test fun furnitureInsideUnitIsFlagged() {
        val table = RawPlane("table", "TABLE", PlaneFacing.HORIZONTAL_UP, Vec3(-1f, 0.9f, -2.7f), Quat.IDENTITY, listOf(
            Vec3(-0.5f, 0f, -0.25f), Vec3(0.5f, 0f, -0.25f), Vec3(0.5f, 0f, 0.25f), Vec3(-0.5f, 0f, 0.25f),
        ))
        val r = RoomModel(room().surfaces + SurfaceFactory.build(listOf(table)))
        val wall = r.surface("back")!!
        val base = LayoutEngine.place("U1", base80, wall, Vec3(-1f, 1f, -3f), r.floorY, emptyList())
        assertTrue(LayoutEngine.conflicts(listOf(base), r).any { it is Conflict.HitsFurniture })
        // A wall cabinet above the table top is fine.
        val high = LayoutEngine.place("U2", wall60, wall, Vec3(-1f, 2.5f, -3f), r.floorY, emptyList())
        assertTrue(LayoutEngine.conflicts(listOf(high), r).none { it is Conflict.HitsFurniture })
    }

    @Test fun serviceSegmentDistanceAndAxisSnap() {
        val pipe = HiddenService("S1", ServiceKind.WATER, "back", WallPoint(-1f, 1.2f), WallPoint(1f, 1.2f))
        near(0.3f, pipe.distanceTo(WallPoint(0f, 1.5f)))
        near(0.5f, pipe.distanceTo(WallPoint(1.5f, 1.2f)))        // past the end: distance to the endpoint
        val snapped = HiddenService.snapToAxis(WallPoint(0f, 1f), WallPoint(1f, 1.08f))
        near(1f, snapped.height)
        val vertical = HiddenService.snapToAxis(WallPoint(0f, 1f), WallPoint(0.05f, 2f))
        near(0f, vertical.offset)
    }

    @Test fun drillsNearServicesAreFlagged() {
        val r = room(); val wall = r.surface("back")!!
        val cab = LayoutEngine.place("U1", wall60, wall, Vec3(-1f, 2.5f, -3f), r.floorY, emptyList())
        // Fixing height = 1.45 + 0.70 - 0.05 = 2.10 m above floor; cable 6 cm below it.
        val cable = HiddenService("S1", ServiceKind.POWER, "back", WallPoint(-2f, 2.04f), WallPoint(0f, 2.04f))
        val plan = InstallPlanner.plan(listOf(cab), listOf(cable))
        assertTrue(plan.drills.all { it.hazard == ServiceKind.POWER })
        near(0.06f, plan.drills.first().hazardDistance)
        assertTrue(plan.steps.any { it.title.startsWith("⚠ Drill") })
        val far = HiddenService("S2", ServiceKind.WATER, "back", WallPoint(-2f, 1.5f), WallPoint(0f, 1.5f))
        assertTrue(InstallPlanner.plan(listOf(cab), listOf(far)).drills.none { it.unsafe })
    }

    @Test fun autoFillAvoidsTheWindowAndServices() {
        val r = room(); val wall = r.surface("back")!!
        val res = dev.plumb.app.domain.layout.AutoFill.fill(wall, r, emptyList(), emptyList(), catalog.items, 1)
        assertEquals(5, res.baseCount)             // 5 × 80 cm under the window line
        assertEquals(3, res.wallCount)             // wall row stops before the window (0.8..1.6)
        assertTrue(LayoutEngine.conflicts(res.units, r).isEmpty())
        assertTrue(res.units.filter { it.item.mount == Mount.WALL }.all { it.right <= 0.8f + 1e-3f })
        // A cable along the wall-cabinet fixing line pushes every wall cabinet out.
        val cable = HiddenService("S1", ServiceKind.POWER, "back", WallPoint(-2f, 2.10f), WallPoint(2f, 2.10f))
        val withCable = dev.plumb.app.domain.layout.AutoFill.fill(wall, r, emptyList(), listOf(cable), catalog.items, 1)
        // The wall row moves off its standard height instead of disappearing.
        assertEquals(3, withCable.wallCount)
        assertTrue(withCable.wallRowShiftM != 0f)
        assertTrue(InstallPlanner.plan(withCable.units, listOf(cable)).drills.none { it.unsafe })
        assertTrue(LayoutEngine.conflicts(withCable.units, r).isEmpty())
    }

    @Test fun unitThroughASideWallIsFlagged() {
        val r = room(); val wall = r.surface("back")!!
        // Side wall at x = -2 faces +X; a cabinet hard against the left end stays clear of it.
        val flush = LayoutEngine.place("U1", base80, wall, Vec3(-1.6f, 1f, -3f), r.floorY, emptyList())
        assertTrue(LayoutEngine.conflicts(listOf(flush), r).none { it is Conflict.HitsWall })
        // Pushed 20 cm past the end it pierces the side wall.
        val through = flush.copy(offset = flush.offset - 0.2f)
        assertTrue(LayoutEngine.conflicts(listOf(through), r).any { it is Conflict.HitsWall })
    }

    @Test fun emptyLayoutHasNoPlan() {
        assertTrue(InstallPlanner.plan(emptyList()).steps.isEmpty())
        assertNull(room().surface("missing"))
    }
}
