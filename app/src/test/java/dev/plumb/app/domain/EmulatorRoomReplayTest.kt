package dev.plumb.app.domain

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.layout.AutoFill
import dev.plumb.app.domain.layout.Conflict
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.domain.layout.Mount
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.domain.model.SurfaceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays the walls, openings and floor the PICO emulator's apartment reported on
 * 27 Dec 2026 (the `SURF` debug dump in PlumbViewModel), so real geometry is covered:
 * real corners between walls, and a wall with a window that the default head pose can't tap.
 */
class EmulatorRoomReplayTest {
    private val catalog = LocalCatalogRepository()

    private fun vertical(id: String, kind: SurfaceKind, w: Float, h: Float, c: Vec3, n: Vec3): Surface {
        val up = Vec3(0f, 1f, 0f)
        val right = Vec3(up.y * n.z - up.z * n.y, up.z * n.x - up.x * n.z, up.x * n.y - up.y * n.x)
        return Surface(id, kind, c, right, up, n, w, h)
    }

    private val a = Vec3(0.44f, 0f, 0.90f)   // walls facing this way
    private val b = Vec3(-0.44f, 0f, -0.90f)
    private val c = Vec3(0.90f, 0f, -0.44f)
    private val d = Vec3(-0.90f, 0f, 0.44f)

    private val room = RoomModel(
        listOf(
            Surface("floor", SurfaceKind.FLOOR, Vec3(0f, 0.40f, 0f), Vec3(1f, 0f, 0f), Vec3(0f, 0f, -1f), Vec3(0f, 1f, 0f), 4.92f, 2.91f),
            vertical("00b5", SurfaceKind.WALL, 1.69f, 3.37f, Vec3(-5.73f, 2.08f, 0.67f), c),
            vertical("00b6", SurfaceKind.WALL, 2.80f, 3.37f, Vec3(-4.10f, 2.08f, 0.82f), a),
            vertical("00b7", SurfaceKind.WALL, 3.82f, 3.37f, Vec3(-2.01f, 2.08f, 1.93f), c),
            vertical("00b9", SurfaceKind.WALL, 4.44f, 3.09f, Vec3(2.21f, 1.93f, 1.99f), b),
            vertical("00c1", SurfaceKind.WALL, 3.32f, 2.07f, Vec3(0.21f, 2.19f, -3.15f), a),
            vertical("00c2", SurfaceKind.WALL, 1.07f, 3.31f, Vec3(-1.57f, 2.05f, -1.76f), a),
            vertical("00c3", SurfaceKind.WALL, 4.27f, 3.37f, Vec3(-4.17f, 2.08f, -1.02f), a),
            vertical("00c4", SurfaceKind.WALL, 0.47f, 2.30f, Vec3(-1.17f, 1.53f, -2.22f), d),
            vertical("00c5", SurfaceKind.WALL, 0.47f, 2.30f, Vec3(1.79f, 1.53f, -3.65f), d),
            vertical("00c8", SurfaceKind.WINDOW, 1.13f, 1.57f, Vec3(-3.74f, 2.16f, -1.17f), a),
            vertical("00ac", SurfaceKind.DOOR, 1.03f, 2.20f, Vec3(-5.69f, 1.49f, 0.65f), c),
        ),
    )

    @Test fun cabinetOverTheRealWindowIsFlagged() {
        val wall = room.surface("00c3")!!
        val win = room.surface("00c8")!!
        val item = catalog.items.first { it.mount == Mount.WALL }
        val u = LayoutEngine.place("U1", item, wall, win.center, room.floorY, emptyList())
        assertTrue(LayoutEngine.conflicts(listOf(u), room).any { it is Conflict.BlocksOpening })
    }

    @Test fun autoFillOnTheWindowWallMakesBothRowsAndKeepsTheWindowClear() {
        val wall = room.surface("00c3")!!
        val win = room.surface("00c8")!!
        val r = AutoFill.fill(wall, room, emptyList(), emptyList(), catalog.items, 1)
        assertTrue("base row expected, got ${r.baseCount}", r.baseCount >= 4)
        assertTrue("wall row expected, got ${r.wallCount}", r.wallCount >= 1)
        // Nothing the auto-fill placed may conflict, including with the real corner walls.
        assertEquals(emptyList<Conflict>(), LayoutEngine.conflicts(r.units, room))
        val winLeft = wall.along(win.center) - win.width / 2f
        val winRight = wall.along(win.center) + win.width / 2f
        r.units.filter { it.item.mount == Mount.WALL }.forEach {
            assertTrue("${it.id} overlaps the window", it.right <= winLeft || it.left >= winRight)
        }
    }

    @Test fun unitsFlushInRealCornersDoNotHitTheSideWalls() {
        // Every wall in the replay: a base cabinet pushed to each end must not report HitsWall.
        val base = catalog.items.first { it.mount == Mount.FLOOR && it.height < 1f }
        room.walls.filter { it.width >= base.width }.forEach { wall ->
            listOf(-1f, 1f).forEach { side ->
                val offset = side * (wall.width - base.width) / 2f
                val u = dev.plumb.app.domain.layout.PlacedUnit("U1", base, wall.id, offset, base.defaultBottomM)
                val hits = LayoutEngine.conflicts(listOf(u), room).filterIsInstance<Conflict.HitsWall>()
                assertTrue("wall ${wall.id} side $side: $hits", hits.isEmpty())
            }
        }
    }
}
