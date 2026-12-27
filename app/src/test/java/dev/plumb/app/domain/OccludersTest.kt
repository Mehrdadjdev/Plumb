package dev.plumb.app.domain

import dev.plumb.app.domain.room.Occluders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OccludersTest {
    @Test fun keepsOnlyTrianglesFullyOnFurniture() {
        val labels = listOf("SOFA", "SOFA", "SOFA", "WALL", "SOFA")
        val idx = listOf(0, 1, 2, 1, 2, 3, 0, 2, 4)
        assertEquals(listOf(0, 1, 2, 0, 2, 4), Occluders.triangles(idx, labels))
    }

    @Test fun structuralSurfacesNeverOcclude() {
        listOf("WALL", "FLOOR", "CEILING", "DOOR", "WINDOW", "VIRTUAL_WALL").forEach {
            assertEquals(it, emptyList<Int>(), Occluders.triangles(listOf(0, 1, 2), List(3) { _ -> it }))
        }
    }

    @Test fun compactRenumbersAndDropsUnusedVertices() {
        val (v, i) = Occluders.compact(listOf("a", "b", "c", "d", "e"), listOf(4, 2, 0, 0, 2, 4))!!
        assertEquals(listOf("e", "c", "a"), v)
        assertEquals(listOf(0, 1, 2, 2, 1, 0), i)
        assertNull(Occluders.compact(listOf("a"), emptyList()))
    }
}
