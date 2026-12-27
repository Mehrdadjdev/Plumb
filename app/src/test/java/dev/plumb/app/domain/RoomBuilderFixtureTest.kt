package dev.plumb.app.domain

import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.domain.room.RoomBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The full room pipeline on the real emulator apartment scan (planes + environment mesh). */
class RoomBuilderFixtureTest {
    private val scan = ScanFixture.apartment
    /** What the app passes: the point the emulator user launched from (tracking origin). */
    private val viewers = listOf(Vec3(0f, 1.6f, 0f))
    private val room = RoomBuilder.build(scan.planes, scan.meshes, viewers)
    private val planesOnly = RoomBuilder.build(scan.planes, emptyList(), viewers)
    private fun s(suffix: String) = room.surfaces.first { it.id.endsWith(suffix) }

    @Test fun fullWindowWallBecomesAWallWithAFullWidthWindow() {
        val wall = room.walls.firstOrNull { it.id.startsWith("glass-wall:") && abs(it.normal.x) > 0.9f }
        assertNotNull("west glass wall missing", wall)
        wall!!
        assertEquals(-4.92f, wall.center.x, 0.1f)
        assertTrue("width ${wall.width}", wall.width > 4.5f)
        val windows = room.openingsOn(wall)
        assertTrue("window on the glass wall", windows.any { it.kind == SurfaceKind.WINDOW && it.end - it.start > 4.5f })
        assertEquals(1, room.walls.count { it.id.startsWith("glass-wall:") && abs(it.normal.x) > 0.9f })
    }

    @Test fun curtainWithOnlyASillBehindIsGlassToo() {
        val north = room.walls.firstOrNull { it.id.startsWith("glass-wall:") && abs(it.normal.z) > 0.9f }
        assertNotNull("north glass wall from the curtain + sill", north)
    }

    @Test fun shelfRecessIsOneNicheWithItsShelves() {
        val niche = room.niches.first { it.backWallId.endsWith("0d3f") }
        assertEquals(listOf(1.50f, 2.06f, 2.59f), niche.shelfYs)
        assertEquals(0.45f, niche.depth, 0.05f)
        listOf("0d4b", "0d4c", "0d3d").forEach { assertEquals(it, SurfaceKind.NICHE_SIDE, s(it).kind) }
        listOf("0d19", "0d1a", "0d24").forEach { assertEquals(it, SurfaceKind.SHELF, s(it).kind) }
        // The side returns are no longer standalone walls.
        assertFalse(room.walls.any { it.id.endsWith("0d4b") || it.id.endsWith("0d4c") })
    }

    @Test fun cabinetRecessIsANicheAndAnLCornerIsNot() {
        assertNotNull(room.niches.firstOrNull { it.backWallId.endsWith("0d46") })
        assertTrue(room.niches.none { it.backWallId.endsWith("0d43") || it.backWallId.endsWith("0d48") })
        assertEquals(2, room.niches.size)
    }

    @Test fun roundedCornersAreCurvesAndTheWallsStopWhereTheyStart() {
        assertEquals(2, room.curves.size)
        val corner = room.curves.first { c -> c.points.any { abs(it.x - 3.4f) < 0.3f && abs(it.z + 0.7f) < 0.3f } }
        assertEquals(0.5f, corner.radiusM, 0.15f)
        assertEquals(0.38f, s("0d3c").insetStart + s("0d3c").insetEnd, 0.05f)
        assertEquals(0.38f, s("0d3b").insetStart + s("0d3b").insetEnd, 0.05f)
        // Each curve starts within a few centimetres of a trimmed wall end: no gap, no overlap.
        room.curves.forEach { c ->
            val ends = room.walls.flatMap { listOf(it.leftEnd(), it.rightEnd()) }
            assertTrue(c.id, ends.any { e -> listOf(c.points.first(), c.points.last()).any { p -> Vec3(e.x - p.x, 0f, e.z - p.z).length() < 0.12f } })
        }
    }

    @Test fun withoutTheMeshPlanesStillWork() {
        assertTrue(planesOnly.curves.isEmpty())
        assertTrue(planesOnly.walls.all { it.insetStart == 0f && it.insetEnd == 0f })
        assertEquals(2, planesOnly.niches.size)
    }

    @Test fun withoutAViewpointTheCorridorWallFlips() {
        // Documents why the launch point is passed: the centroid fallback gets 0d3b wrong.
        val blind = RoomBuilder.build(scan.planes, scan.meshes)
        assertTrue(blind.surfaces.first { it.id.endsWith("0d3b") }.normal.z < -0.9f)
    }

    @Test fun corridorWallFacesTheCorridor() {
        // 0d3b runs along z = -0.48 east of the main room; the corridor (and the door) is at +z.
        assertTrue("normal ${s("0d3b").normal}", s("0d3b").normal.z > 0.9f)
        assertTrue(s("0d3e").normal.z > 0.9f)
        assertTrue(s("0d48").normal.z < -0.9f)
    }
}
