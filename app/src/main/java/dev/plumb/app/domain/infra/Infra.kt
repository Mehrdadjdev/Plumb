package dev.plumb.app.domain.infra

import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.model.WallPoint
import kotlin.math.max
import kotlin.math.min

/** Visible fittings that betray what runs inside the wall behind them. */
enum class FixtureKind(val label: String, val service: ServiceKind) {
    SOCKET("Socket", ServiceKind.POWER),
    SWITCH("Light switch", ServiceKind.POWER),
    WALL_LIGHT("Wall light", ServiceKind.POWER),
    CONSUMER_UNIT("Fuse box", ServiceKind.POWER),
    SINK("Sink or tap", ServiceKind.WATER),
    TOILET("Toilet", ServiceKind.WATER),
    SHOWER("Shower or bath", ServiceKind.WATER),
    RADIATOR("Radiator", ServiceKind.WATER),
}

/**
 * Where a piece of infrastructure knowledge came from. Ordered from weakest to strongest; the
 * UI must never present an [INFERRED] zone like a [TRACED] or [DOCUMENT] one.
 */
enum class Provenance(val label: String) {
    INFERRED("guessed from fittings"),
    DOCUMENT("from a house document"),
    TRACED("traced by you"),
}

/** A fitting the user showed on a wall. [point] is its centre in wall coordinates. */
data class Fixture(val id: String, val kind: FixtureKind, val wallId: String, val point: WallPoint)

/**
 * An axis-aligned rectangle on a wall: [start]/[end] along the wall from its centre, [bottom]/[top]
 * heights above the floor, meters.
 */
data class WallRect(val start: Float, val end: Float, val bottom: Float, val top: Float) {
    val width: Float get() = end - start
    val height: Float get() = top - bottom
    val isEmpty: Boolean get() = width <= MIN_SIZE_M || height <= MIN_SIZE_M

    fun contains(p: WallPoint, margin: Float = 0f): Boolean =
        p.offset >= start - margin && p.offset <= end + margin && p.height >= bottom - margin && p.height <= top + margin

    fun intersect(o: WallRect): WallRect? {
        val r = WallRect(max(start, o.start), min(end, o.end), max(bottom, o.bottom), min(top, o.top))
        return r.takeUnless { it.width <= 0f || it.height <= 0f }
    }

    /** This rectangle with [cut] removed, as up to four non-overlapping rectangles. */
    fun minus(cut: WallRect): List<WallRect> {
        val i = intersect(cut) ?: return listOf(this)
        return listOf(
            WallRect(start, i.start, bottom, top),
            WallRect(i.end, end, bottom, top),
            WallRect(i.start, i.end, bottom, i.bottom),
            WallRect(i.start, i.end, i.top, top),
        ).filterNot { it.isEmpty }
    }

    companion object {
        /** Slivers thinner than this are dropped after subtraction. */
        const val MIN_SIZE_M = 0.02f
    }
}

/**
 * The user's own knowledge that a stretch of wall carries none of [kinds], for example "I've
 * seen behind this wall, there is no pipe". It removes guessed zones; it never removes a traced
 * service or one from a document, because the drill warning for those must stay.
 */
data class ClearClaim(val id: String, val wallId: String, val rect: WallRect, val kinds: Set<ServiceKind>)

/**
 * A band of wall where a pipe or cable probably runs. [confidence] is 0..1 and only orders the
 * guesses: it is not a measured probability.
 */
data class InferredZone(
    val id: String,
    val kind: ServiceKind,
    val wallId: String,
    val rect: WallRect,
    val confidence: Float,
    val reason: String,
    val provenance: Provenance = Provenance.INFERRED,
)
