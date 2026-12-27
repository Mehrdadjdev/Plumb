package dev.plumb.app.ui.plumb

import dev.plumb.app.domain.geom.Vec3
import kotlin.math.atan2

/** Where a panel goes, relative to the head at the moment it was docked, and its yaw (degrees). */
data class PanelPose(val position: Vec3, val yawDeg: Float)

/**
 * Head-relative layout of the two windows: one each side of the line of sight, slightly low,
 * each turned toward the eye. The space straight ahead stays free so walls can still be tapped
 * through the gap. Pure, so it is unit-testable without the SDK.
 */
object PanelDock {
    private const val DISTANCE_M = 1.55f
    private const val SIDE_M = 0.64f
    private const val DROP_M = 0.15f

    val control: PanelPose = pose(SIDE_M)
    val plan: PanelPose = pose(-SIDE_M)

    /** The recall chip: centred, low in view and close, so it is reachable wherever the panels are. */
    val chip: PanelPose = PanelPose(Vec3(0f, -0.42f, -0.9f), 0f)

    private fun pose(x: Float): PanelPose {
        val p = Vec3(x, -DROP_M, -DISTANCE_M)
        return PanelPose(p, yawToward(p, Vec3(0f, 0f, 0f)))
    }

    /** Yaw that turns a panel's +Z (its front) toward [eye]. */
    fun yawToward(p: Vec3, eye: Vec3): Float = Math.toDegrees(atan2((eye.x - p.x).toDouble(), (eye.z - p.z).toDouble())).toFloat()
}
