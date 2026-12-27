package dev.plumb.app.domain

import dev.plumb.app.domain.infra.ClearClaim
import dev.plumb.app.domain.infra.Fixture
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.infra.InfraInference
import dev.plumb.app.domain.infra.Provenance
import dev.plumb.app.domain.infra.WallInfo
import dev.plumb.app.domain.infra.WallRect
import dev.plumb.app.domain.infra.ZoneRules
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.WallPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InfraInferenceTest {
    private val wall = WallInfo("wall-A", start = -2f, end = 2f, height = 2.6f)
    private val switch = Fixture("F1", FixtureKind.SWITCH, "wall-A", WallPoint(1.2f, 1.05f))
    private val socket = Fixture("F2", FixtureKind.SOCKET, "wall-A", WallPoint(-0.5f, 0.30f))
    private val sink = Fixture("F3", FixtureKind.SINK, "wall-A", WallPoint(0.4f, 0.85f))

    @Test
    fun aWallWithoutFittingsGetsNoGuess() {
        assertTrue(InfraInference.infer(listOf(wall), emptyList()).isEmpty())
    }

    @Test
    fun aSwitchPredictsACableStraightAboveItAndAlongTheCeilingZone() {
        val zones = InfraInference.infer(listOf(wall), listOf(switch))
        val above = InfraInference.strongestAt(zones, "wall-A", WallPoint(1.2f, 1.9f), 0f)
        assertNotNull(above)
        assertEquals(ServiceKind.POWER, above!!.kind)
        assertEquals(InfraInference.Weight.ABOVE_SWITCH, above.confidence)
        // DIN 18015-3: 15–45 cm below the ceiling, across the whole wall.
        val ceiling = InfraInference.strongestAt(zones, "wall-A", WallPoint(-1.5f, 2.3f), 0f)
        assertEquals(InfraInference.Weight.CEILING_BAND, ceiling!!.confidence)
        // Below the switch, away from edges and bands, there is no guess.
        assertNull(InfraInference.strongestAt(zones, "wall-A", WallPoint(1.2f, 0.7f), 0f))
        assertTrue(zones.all { it.provenance == Provenance.INFERRED })
    }

    @Test
    fun aSocketAddsBothDirectionsAndTheFloorZone() {
        val zones = InfraInference.infer(listOf(wall), listOf(socket))
        assertEquals(InfraInference.Weight.ABOVE_SOCKET, InfraInference.strongestAt(zones, "wall-A", WallPoint(-0.5f, 1.2f), 0f)!!.confidence)
        assertEquals(InfraInference.Weight.BELOW_SOCKET, InfraInference.strongestAt(zones, "wall-A", WallPoint(-0.5f, 0.05f), 0f)!!.confidence)
        assertEquals(InfraInference.Weight.FLOOR_BAND, InfraInference.strongestAt(zones, "wall-A", WallPoint(1.0f, 0.3f), 0f)!!.confidence)
    }

    @Test
    fun ukRulesRunLevelWithTheSocketInsteadOfAFloorZone() {
        val zones = InfraInference.infer(listOf(wall), listOf(socket), rules = ZoneRules.BS_7671)
        assertEquals(InfraInference.Weight.SOCKET_LINE, InfraInference.strongestAt(zones, "wall-A", WallPoint(1.0f, 0.30f), 0f)!!.confidence)
        assertNull(InfraInference.strongestAt(zones, "wall-A", WallPoint(1.0f, 0.45f), 0f))
    }

    @Test
    fun aSinkPredictsPipesBelowItAndLowAlongTheWall() {
        val zones = InfraInference.infer(listOf(wall), listOf(sink))
        assertTrue(zones.all { it.kind == ServiceKind.WATER })
        assertEquals(InfraInference.Weight.BELOW_WATER, InfraInference.strongestAt(zones, "wall-A", WallPoint(0.4f, 0.6f), 0f)!!.confidence)
        assertNull(InfraInference.strongestAt(zones, "wall-A", WallPoint(0.4f, 1.5f), 0f))
    }

    @Test
    fun nothingIsGuessedInsideADoorOrWindow() {
        val withDoor = wall.copy(openings = listOf(WallRect(0.9f, 1.8f, 0f, 2.1f)))
        val zones = InfraInference.infer(listOf(withDoor), listOf(switch.copy(point = WallPoint(0.6f, 1.05f))))
        assertNull(InfraInference.strongestAt(zones, "wall-A", WallPoint(1.3f, 1.0f), 0f))
        assertTrue(zones.none { z -> z.rect.intersect(WallRect(0.9f, 1.8f, 0f, 2.1f)) != null })
    }

    @Test
    fun theUsersKnowledgeRemovesOnlyThatKindOfGuess() {
        val claim = ClearClaim("C1", "wall-A", WallRect(-2f, 2f, 0f, 2.6f), setOf(ServiceKind.WATER))
        val zones = InfraInference.infer(listOf(wall), listOf(switch, sink), listOf(claim))
        assertTrue(zones.none { it.kind == ServiceKind.WATER })
        assertTrue(zones.any { it.kind == ServiceKind.POWER })
    }

    @Test
    fun aPartialClaimSplitsTheBandAroundIt() {
        val claim = ClearClaim("C1", "wall-A", WallRect(-1f, 0f, 0f, 2.6f), setOf(ServiceKind.POWER))
        val zones = InfraInference.infer(listOf(wall), listOf(switch), listOf(claim))
        assertNull(InfraInference.strongestAt(zones, "wall-A", WallPoint(-0.5f, 2.3f), 0f))
        assertNotNull(InfraInference.strongestAt(zones, "wall-A", WallPoint(-1.5f, 2.3f), 0f))
        assertNotNull(InfraInference.strongestAt(zones, "wall-A", WallPoint(0.5f, 2.3f), 0f))
    }

    @Test
    fun rectSubtractionCoversTheRemainderWithoutOverlap() {
        val r = WallRect(0f, 4f, 0f, 2f)
        val parts = r.minus(WallRect(1f, 2f, 0.5f, 1f))
        assertEquals(4, parts.size)
        val area = parts.sumOf { (it.width * it.height).toDouble() }
        assertEquals(8.0 - 0.5, area, 1e-4)
        assertFalse(parts.any { it.contains(WallPoint(1.5f, 0.75f)) })
    }

    @Test
    fun zonesStayInsideTheWall() {
        val zones = InfraInference.infer(listOf(wall), listOf(switch, socket, sink))
        assertTrue(zones.all { it.rect.start >= -2f && it.rect.end <= 2f && it.rect.bottom >= 0f && it.rect.top <= 2.6f })
        assertEquals(zones.size, zones.map { it.id }.toSet().size)
    }

    @Test
    fun ukRulesExpectCablesLevelWithAndBelowASwitch() {
        val uk = InfraInference.infer(listOf(wall), listOf(switch), rules = ZoneRules.BS_7671)
        // BS 7671 522.6.202: horizontally or vertically in line with the accessory.
        assertNotNull("level with the switch", InfraInference.strongestAt(uk, "wall-A", WallPoint(0.8f, 1.05f), 0f))
        assertNotNull("below the switch", InfraInference.strongestAt(uk, "wall-A", WallPoint(1.2f, 0.5f), 0f))
        val fuse = Fixture("F9", FixtureKind.CONSUMER_UNIT, "wall-A", WallPoint(-1.0f, 1.6f))
        val ukFuse = InfraInference.infer(listOf(wall), listOf(fuse), rules = ZoneRules.BS_7671)
        assertNotNull("level with the fuse box", InfraInference.strongestAt(ukFuse, "wall-A", WallPoint(0.5f, 1.6f), 0f))
        // DIN has no such line for a switch.
        val eu = InfraInference.infer(listOf(wall), listOf(switch))
        assertNull(InfraInference.strongestAt(eu, "wall-A", WallPoint(0.8f, 1.05f), 0f))
    }
}
