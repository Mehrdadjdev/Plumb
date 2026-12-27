package dev.plumb.app.ui.plumb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PanelDockTest {
    @Test fun panelsSitEitherSideOfTheGazeAndTurnTowardTheEye() {
        val c = PanelDock.control; val p = PanelDock.plan
        assertTrue(c.position.x > 0.5f && p.position.x < -0.5f)
        assertTrue(c.position.z < -1f && p.position.z < -1f)
        // Right panel turns left (negative yaw), left panel turns right, by the same amount.
        assertTrue(c.yawDeg < -10f && p.yawDeg > 10f)
        assertEquals(-c.yawDeg, p.yawDeg, 1e-3f)
    }

    @Test fun theLineOfSightStaysFreeForTappingWalls() {
        // Panels are 600 dp wide at 1.25 scale (~0.47 m): the inner edges leave a gap ahead.
        val halfWidth = 0.47f / 2f
        assertTrue(PanelDock.control.position.x - halfWidth > 0.3f)
    }

    @Test fun chipIsCloseLowAndCentred() {
        val chip = PanelDock.chip
        assertEquals(0f, chip.position.x, 1e-4f)
        assertTrue(chip.position.y < -0.3f && abs(chip.position.z) < 1.2f)
    }
}
