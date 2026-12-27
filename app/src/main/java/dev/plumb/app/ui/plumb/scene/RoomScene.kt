package dev.plumb.app.ui.plumb.scene

import com.pico.spatial.ui.foundation.content.setAccessibilityActions

import com.pico.spatial.core.container.SpatialViewContent


import com.pico.spatial.core.ecs.AccessibilityComponent


import dev.plumb.app.ui.plumb.drawFloorY

import dev.plumb.app.ui.plumb.FLOOR_PAD_ID

import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.DrawOrderGroup
import com.pico.spatial.core.ecs.DrawOrderGroupComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.Resource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat as SdkQuat
import com.pico.spatial.core.math.Vector3
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.install.InstallPlan
import dev.plumb.app.domain.install.InstallPlanner
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.layout.Finish
import dev.plumb.app.domain.layout.Conflict
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.domain.layout.Mount
import dev.plumb.app.domain.layout.PlacedUnit
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.infra.WallRect
import dev.plumb.app.domain.model.CurvedWall
import dev.plumb.app.domain.model.RawMesh
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.SurfaceKind
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.ui.plumb.Mode
import dev.plumb.app.ui.plumb.PlumbUiState
import kotlin.math.abs
import kotlin.math.sin


/**
 * Real-world occlusion. The camera view (passthrough) has no depth, so real furniture is
 * re-created from the environment mesh as invisible occluders: zero alpha, depth written.
 * They draw first in [drawOrder]; every virtual entity draws after them in the same group and is
 * depth-tested against them, so whatever lies behind real furniture is not drawn there.
 * (An OPAQUE occluder would write alpha 1 and show black instead of the camera view.)
 */
private val OCCLUDER_BLENDING = BlendingMode.TRANSPARENT
private const val OCCLUDER_ALPHA = 0f
private val OCCLUDER_COLOR = Color4(0f, 0f, 0f, OCCLUDER_ALPHA)
/**
 * Draw order inside the group. Measured on the PICO emulator (SDK 6.3.4): the entity with the
 * smaller order draws first. Occluders must draw first; with the orders swapped, nothing is hidden.
 */
private const val ORDER_OCCLUDER = 1
private const val ORDER_CONTENT = 100

/**
 * Owns every Entity and resource of the room overlay, the placed units and the install
 * markers. All children of [tracking] use platform tracking-space coordinates.
 * Main thread only; [close] destroys Entities before resources.
 */
internal class RoomScene(
    /** Accessible stand-in for the closing floor tap of the "draw walls" tool. */
    private val onCloseRoom: () -> Unit = {},
) : AutoCloseable {
    private val resources = mutableListOf<Resource>()
    /** Resources of the current room overlay only; released whenever the room is rebuilt. */
    private val roomResources = mutableListOf<Resource>()
    private var closed = false

    val root = Entity().apply { setName("Plumb_Root") }
    /** Frame equal to the platform tracking space, expressed under [root]. */
    val tracking = Entity().apply { setName("Plumb_Tracking") }
    private val roomLayer = Entity().apply { setName("Plumb_Room") }
    private val unitLayer = Entity().apply { setName("Plumb_Units") }
    private val markerLayer = Entity().apply { setName("Plumb_Markers") }
    private val occluderLayer = Entity().apply { setName("Plumb_Occluders") }
    /** "Draw walls" tool: an invisible floor to tap on, plus the corners marked so far. */
    private val floorLayer = Entity().apply { setName("Plumb_FloorPad") }
    private var shownFloorKey: Any? = null
    private var floorPad: Entity? = null
    private val padShape by lazy { own(ShapeResource.createBox(Vector3(FLOOR_PAD_SIZE, FLOOR_PAD_THICKNESS, FLOOR_PAD_SIZE))) }
    /** One entity per environment-mesh anchor; replaced only when that anchor's mesh changes. */
    private val occluders = HashMap<String, Occluder>()
    private class Occluder(val entity: Entity, val mesh: MeshResource, val key: Int)

    private val wallByEntity = HashMap<Entity, String>()
    private val unitByEntity = HashMap<Entity, String>()
    private val wallHighlights = HashMap<String, Entity>()
    private val pulsing = mutableListOf<Entity>()
    private val pulsingAlongWall = mutableListOf<Entity>()

    private var shownRoom: RoomModel? = null
    private var shownUnitsKey: Any? = null
    private var shownMarkersKey: Any? = null
    private var selectedWall: String? = null

    private lateinit var physics: PhysicsMaterialResource
    private lateinit var wallTint: UnlitMaterial
    private lateinit var wallSelectedTint: UnlitMaterial
    private lateinit var edge: UnlitMaterial
    private lateinit var openingTint: UnlitMaterial
    private lateinit var openingEdge: UnlitMaterial
    private lateinit var nicheTint: UnlitMaterial
    private lateinit var shelfTint: UnlitMaterial
    private lateinit var shelfEdge: UnlitMaterial
    private lateinit var curveTint: UnlitMaterial
    private lateinit var curveEdge: UnlitMaterial
    private lateinit var oak: PhysicallyBasedMaterial
    private lateinit var white: PhysicallyBasedMaterial
    private lateinit var graphite: PhysicallyBasedMaterial
    private lateinit var front: PhysicallyBasedMaterial
    private lateinit var handle: PhysicallyBasedMaterial
    private lateinit var selectedMat: PhysicallyBasedMaterial
    private lateinit var conflictMat: PhysicallyBasedMaterial
    /** Only a guessed zone is in the way: a softer amber than a measured conflict. */
    private lateinit var cautionMat: PhysicallyBasedMaterial
    private lateinit var ghost: UnlitMaterial
    private lateinit var ghostActive: UnlitMaterial
    private lateinit var laser: UnlitMaterial
    private lateinit var laserDim: UnlitMaterial
    private lateinit var drill: UnlitMaterial
    private lateinit var drillDim: UnlitMaterial
    private lateinit var drillWarn: UnlitMaterial
    private lateinit var drillWarnDim: UnlitMaterial
    /** Hole inside a guessed zone: pale corner ticks, never the full amber frame of a traced hazard. */
    private lateinit var drillGuess: UnlitMaterial
    private lateinit var water: UnlitMaterial
    private lateinit var waterBand: UnlitMaterial
    private lateinit var power: UnlitMaterial
    private lateinit var powerBand: UnlitMaterial
    /** Guessed zones, by confidence tier (low, mid, high): faint fills, so they never read like traced lines. */
    private lateinit var guessPower: List<UnlitMaterial>
    private lateinit var guessWater: List<UnlitMaterial>
    private lateinit var guessPowerEdge: UnlitMaterial
    private lateinit var guessWaterEdge: UnlitMaterial
    private lateinit var clearFill: UnlitMaterial
    private lateinit var clearEdge: UnlitMaterial
    private lateinit var fixtureRim: UnlitMaterial
    private lateinit var guide: UnlitMaterial
    private lateinit var unitBox: MeshResource
    private lateinit var occluderMat: UnlitMaterial
    private val drawOrder: DrawOrderGroup = DrawOrderGroup.create()

    fun build(trackingPosition: Vector3, trackingRotation: SdkQuat) {
        root.addChild(tracking)
        transform(tracking).apply {
            setPosition(trackingPosition)
            setQuaternion(trackingRotation)
        }
        tracking.addChild(roomLayer)
        tracking.addChild(unitLayer)
        tracking.addChild(markerLayer)
        tracking.addChild(floorLayer)
        tracking.addChild(occluderLayer)

        val light = Entity().apply { setName("Plumb_KeyLight") }
        root.addChild(light)
        light.components.set(DirectionalLightComponent(Color4(1f, 0.97f, 0.92f, 1f), 1600f))
        transform(light).setEulerAngles(EulerAngles(pitch = -50f, yaw = -20f, roll = 0f))

        physics = own(PhysicsMaterialResource())
        wallTint = unlit(Color4(0.35f, 0.8f, 1f, 1f), 0.06f)
        wallSelectedTint = unlit(Color4(0.2f, 0.75f, 1f, 1f), 0.22f)
        edge = unlit(Color4(0.3f, 0.85f, 1f, 1f))
        openingTint = unlit(Color4(1f, 0.65f, 0.1f, 1f), 0.25f)
        openingEdge = unlit(Color4(1f, 0.7f, 0.15f, 1f))
        nicheTint = unlit(Color4(0.35f, 0.8f, 1f, 1f), 0.03f)
        shelfTint = unlit(Color4(0.75f, 0.55f, 1f, 1f), 0.3f)
        shelfEdge = unlit(Color4(0.8f, 0.6f, 1f, 1f))
        curveTint = unlit(Color4(0.35f, 0.8f, 1f, 1f), 0.1f)
        curveEdge = unlit(Color4(0.3f, 0.85f, 1f, 1f))
        oak = pbr(Color4(0.72f, 0.55f, 0.38f, 1f), 0.6f)
        white = pbr(Color4(0.93f, 0.93f, 0.91f, 1f), 0.45f)
        graphite = pbr(Color4(0.25f, 0.27f, 0.3f, 1f), 0.5f)
        front = pbr(Color4(0.97f, 0.97f, 0.96f, 1f), 0.35f)
        handle = pbr(Color4(0.15f, 0.15f, 0.16f, 1f), 0.3f).apply { setMetallic(0.8f) }
        selectedMat = pbr(Color4(0.55f, 0.85f, 1f, 1f), 0.4f).apply { setEmissiveColor(Color4(0.05f, 0.25f, 0.4f, 1f)) }
        conflictMat = pbr(Color4(1f, 0.45f, 0.4f, 1f), 0.5f).apply { setEmissiveColor(Color4(0.35f, 0.04f, 0.02f, 1f)) }
        cautionMat = pbr(Color4(1f, 0.85f, 0.55f, 1f), 0.5f).apply { setEmissiveColor(Color4(0.25f, 0.15f, 0.0f, 1f)) }
        occluderMat = occluderMaterial()
        ghost = unlit(Color4(0.85f, 0.9f, 1f, 1f), 0.18f)
        ghostActive = unlit(Color4(0.4f, 0.85f, 1f, 1f), 0.45f)
        laser = unlit(Color4(0.2f, 1f, 0.35f, 1f))
        laserDim = unlit(Color4(0.2f, 1f, 0.35f, 1f), 0.25f)
        drill = unlit(Color4(1f, 0.15f, 0.15f, 1f))
        drillDim = unlit(Color4(1f, 0.3f, 0.3f, 1f), 0.3f)
        guide = unlit(Color4(0.3f, 0.85f, 1f, 1f))
        drillWarn = unlit(Color4(1f, 0.7f, 0.05f, 1f))
        drillWarnDim = unlit(Color4(1f, 0.7f, 0.05f, 1f), 0.35f)
        drillGuess = unlit(Color4(1f, 0.92f, 0.55f, 1f), 0.75f)
        water = unlit(Color4(0.15f, 0.55f, 1f, 1f))
        waterBand = unlit(Color4(0.15f, 0.55f, 1f, 1f), 0.16f)
        power = unlit(Color4(1f, 0.78f, 0.1f, 1f))
        powerBand = unlit(Color4(1f, 0.78f, 0.1f, 1f), 0.16f)
        guessPower = listOf(0.16f, 0.26f, 0.38f).map { unlit(Color4(1f, 0.55f, 0.0f, 1f), it) }
        guessWater = listOf(0.16f, 0.26f, 0.38f).map { unlit(Color4(0.05f, 0.45f, 1f, 1f), it) }
        guessPowerEdge = unlit(Color4(1f, 0.55f, 0.0f, 1f))
        guessWaterEdge = unlit(Color4(0.05f, 0.45f, 1f, 1f))
        clearFill = unlit(Color4(0.2f, 0.9f, 0.45f, 1f), 0.12f)
        clearEdge = unlit(Color4(0.2f, 0.9f, 0.45f, 1f), 0.85f)
        fixtureRim = unlit(Color4(1f, 1f, 1f, 1f))
        unitBox = own(MeshResource.createBox(Vector3(1f, 1f, 1f), 0f))
    }

    /** Wall id if [e] is a tappable wall surface. */
    fun wallIdOf(e: Entity?): String? = e?.let { if (it == floorPad) FLOOR_PAD_ID else wallByEntity[it] }

    /** Unit id if [e] (or its parent chain) is a placed unit. */
    fun unitIdOf(e: Entity?): String? {
        var cur = e
        repeat(3) {
            val c = cur ?: return null
            unitByEntity[c]?.let { return it }
            cur = c.getParent()
        }
        return null
    }

    fun isTappable(e: Entity?): Boolean = wallIdOf(e) != null || unitIdOf(e) != null

    /** Brings the scene in step with [state]; cheap when nothing relevant changed. */
    fun sync(state: PlumbUiState, viewContent: SpatialViewContent) {
        if (closed) return
        if (state.room !== shownRoom) {
            rebuildRoom(state.room)
            shownRoom = state.room
            selectedWall = null
        }
        // In INSTALL the wall tint is dropped so the green and red markers read clearly.
        val highlight = state.selectedWallId?.takeIf { state.mode != Mode.INSTALL }
        if (highlight != selectedWall) {
            selectedWall?.let { wallHighlights[it]?.enabled = false }
            highlight?.let { wallHighlights[it]?.enabled = true }
            selectedWall = highlight
        }
        val unitsKey = listOf(state.units, state.selectedUnitId, state.conflicts, state.mode, state.currentStep, state.room)
        if (unitsKey != shownUnitsKey) {
            rebuildUnits(state)
            shownUnitsKey = unitsKey
        }
        val markersKey = listOf(
            state.mode, state.plan, state.currentStep, state.room, state.selectedUnitId, state.units, state.services, state.pendingServiceStart,
            state.fixtures, state.zones, state.claims, state.showGuesses, state.pendingClearStart, state.clearTool,
        )
        if (markersKey != shownMarkersKey) {
            rebuildMarkers(state)
            shownMarkersKey = markersKey
        }
        val floorKey = listOf(state.wallTool, state.drawFloorY, state.launchFloor, state.firstCorner, state.lastCorner)
        if (floorKey != shownFloorKey) {
            rebuildFloorPad(state, viewContent)
            shownFloorKey = floorKey
        }
    }

    private fun rebuildFloorPad(state: PlumbUiState, viewContent: SpatialViewContent) {
        clear(floorLayer)
        floorPad = null
        if (!state.wallTool) return
        val y = state.drawFloorY
        val at = state.launchFloor ?: Vec3(0f, y, 0f)
        val pad = Entity().apply { setName("FloorPad") }
        floorLayer.addChild(pad)
        transform(pad).setPosition(Vector3(at.x, y - FLOOR_PAD_THICKNESS / 2f, at.z))
        pad.components.set(CollisionComponent(listOf(padShape), physics))
        pad.components.set(InteractableComponent())
        pad.components.set(AccessibilityComponent(label = "Floor for drawing walls", value = "Tap where a wall meets the floor to mark a corner"))
        viewContent.setAccessibilityActions(entity = pad, semanticId = "plumb.floor_pad") {
            onClick("Close room") { onCloseRoom(); true }
        }
        // A faint floor tint so the user sees where taps land.
        box(pad, "FloorPadTint", Vector3(FLOOR_PAD_TINT, 0.002f, FLOOR_PAD_TINT), Vector3(0f, FLOOR_PAD_THICKNESS / 2f + 0.002f, 0f), wallTint)
        floorPad = pad
        state.firstCorner?.let { corner(it, "FirstCorner", 0.16f, clearEdge) }
        state.lastCorner?.takeIf { it != state.firstCorner }?.let { corner(it, "LastCorner", 0.10f, drillWarn) }
    }

    private fun corner(p: Vec3, name: String, size: Float, m: Material) {
        val e = Entity().apply { setName(name) }
        floorLayer.addChild(e)
        transform(e).setPosition(Vector3(p.x, p.y + 0.01f, p.z))
        box(e, "${name}_Dot", Vector3(size, 0.01f, size), Vector3(0f, 0f, 0f), m)
        box(e, "${name}_Post", Vector3(0.02f, 0.6f, 0.02f), Vector3(0f, 0.3f, 0f), m)
        pulsing += e
    }

    /** Gentle pulse on the active install markers; call once per frame. */
    fun animate(timeS: Float) {
        if (closed) return
        val s = 1f + 0.25f * (0.5f + 0.5f * sin(timeS * 5f))
        pulsing.forEach { if (it.valid) transform(it).setScaleVector(Vector3(s)) }
        val g = 0.6f + 0.8f * (0.5f + 0.5f * sin(timeS * 5f))
        pulsingAlongWall.forEach { if (it.valid) transform(it).setScaleVector(Vector3(1f, g, 1f)) }
    }

    private fun rebuildRoom(room: RoomModel) {
        clear(roomLayer)
        roomResources.asReversed().forEach { it.close() }
        roomResources.clear()
        wallByEntity.clear()
        wallHighlights.clear()
        room.walls.forEachIndexed { i, w ->
            // Only the flat, usable part: the mesh may show a rounded corner at either end.
            val c = w.center + w.right * ((w.usableStart + w.usableEnd) / 2f)
            val uw = w.usableWidth
            val node = framed(roomLayer, "Wall_$i", c, w.right, w.up, w.normal)
            node.components.set(CollisionComponent(listOf(ownRoom(ShapeResource.createBox(Vector3(uw, w.height, 0.04f)))), physics))
            node.components.set(InteractableComponent())
            box(node, "WallTint_$i", Vector3(uw, w.height, 0.002f), Vector3(0f, 0f, 0.004f), wallTint)
            val hl = box(node, "WallSelected_$i", Vector3(uw, w.height, 0.002f), Vector3(0f, 0f, 0.006f), wallSelectedTint)
            hl.enabled = false
            outline(node, uw, w.height, edge, 0.006f)
            wallByEntity[node] = w.id
            wallHighlights[w.id] = hl
        }
        room.openings.forEachIndexed { i, o ->
            val node = framed(roomLayer, "Opening_$i", o.center, o.right, o.up, o.normal)
            box(node, "OpeningTint_$i", Vector3(o.width, o.height, 0.002f), Vector3(0f, 0f, 0.01f), openingTint)
            outline(node, o.width, o.height, openingEdge, 0.008f)
        }
        // Recess sides and headers: shown, but not tappable (nothing mounts on them).
        room.surfaces.filter { it.kind == SurfaceKind.NICHE_SIDE && abs(it.normal.y) < 0.5f }.forEachIndexed { i, sd ->
            val node = framed(roomLayer, "NicheSide_$i", sd.center, sd.right, sd.up, sd.normal)
            box(node, "NicheSideTint_$i", Vector3(sd.width, sd.height, 0.002f), Vector3(0f, 0f, 0.004f), nicheTint)
            outline(node, sd.width, sd.height, edge, 0.004f)
        }
        room.shelves.forEachIndexed { i, sh ->
            val node = framed(roomLayer, "Shelf_$i", sh.center, sh.right, sh.up, sh.normal)
            box(node, "ShelfTint_$i", Vector3(sh.width, sh.height, 0.002f), Vector3(0f, 0f, 0.006f), shelfTint)
            outline(node, sh.width, sh.height, shelfEdge, 0.008f)
        }
        room.curves.forEachIndexed { i, c -> drawCurve(i, c) }
    }

    /** A curved run as one translucent strip (both faces) plus top and bottom edge lines. */
    private fun drawCurve(i: Int, c: CurvedWall) {
        val pts = c.points
        if (pts.size < 2) return
        val positions = ArrayList<Vector3>()
        val normals = ArrayList<Vector3>()
        pts.forEachIndexed { k, p ->
            val prev = pts[(k - 1).coerceAtLeast(0)]; val next = pts[(k + 1).coerceAtMost(pts.size - 1)]
            val t = Vec3(next.x - prev.x, 0f, next.z - prev.z).normalized()
            val n = Vec3(-t.z, 0f, t.x)
            positions += Vector3(p.x, c.bottomY, p.z); positions += Vector3(p.x, c.topY, p.z)
            normals += Vector3(n.x, 0f, n.z); normals += Vector3(n.x, 0f, n.z)
        }
        val indices = ArrayList<Int>()
        for (k in 0 until pts.size - 1) {
            val b0 = 2 * k; val t0 = b0 + 1; val b1 = b0 + 2; val t1 = b0 + 3
            indices += listOf(b0, b1, t1, b0, t1, t0)   // one face
            indices += listOf(b0, t1, b1, b0, t0, t1)   // and the other
        }
        val mesh = runCatching { ownRoom(MeshResource.createWithMeshModel(MeshModel(positions, indices, normals), name = "plumb_curve_${c.id.hashCode()}")) }.getOrNull() ?: return
        val strip = Entity().apply { setName("Curve_$i") }
        roomLayer.addChild(strip)
        strip.components.set(ModelComponent(mesh, curveTint))
        strip.components.set(DrawOrderGroupComponent(drawOrder, ORDER_CONTENT))
        pts.zipWithNext().forEachIndexed { k, (a, b) ->
            val dir = Vec3(b.x - a.x, 0f, b.z - a.z)
            val len = dir.length()
            if (len < 0.005f) return@forEachIndexed
            val r = dir.normalized()
            val n = Vec3(-r.z, 0f, r.x)
            listOf(c.bottomY, c.topY).forEachIndexed { e, y ->
                val node = framed(roomLayer, "CurveEdge_${i}_${k}_$e", Vec3((a.x + b.x) / 2f, y, (a.z + b.z) / 2f), r, Vec3.UP, n)
                box(node, "CurveEdgeBar_${i}_${k}_$e", Vector3(len, 0.008f, 0.008f), Vector3(0f, 0f, 0f), curveEdge)
            }
        }
    }

    private fun rebuildUnits(state: PlumbUiState) {
        clear(unitLayer)
        unitByEntity.clear()
        val floorY = state.room.floorY
        val activeUnits = state.plan.steps.getOrNull(state.currentStep)?.unitIds.orEmpty()
        state.units.forEach { u ->
            val wall = state.room.surface(u.wallId) ?: return@forEach
            val pose = LayoutEngine.pose(u, wall, floorY)
            val node = framed(unitLayer, "Unit_${u.id}", pose.center, pose.right, pose.up, pose.normal)
            val size = Vector3(u.item.width, u.item.height, u.item.depth)
            node.components.set(CollisionComponent(listOf(own(ShapeResource.createBox(size))), physics))
            node.components.set(InteractableComponent())
            unitByEntity[node] = u.id
            if (state.mode == Mode.INSTALL) {
                box(node, "Ghost_${u.id}", size, Vector3(0f, 0f, 0f), if (u.id in activeUnits) ghostActive else ghost)
            } else {
                val carcass = when {
                    state.conflictsFor(u.id).any { it !is Conflict.InGuessedZone } -> conflictMat
                    state.conflictsFor(u.id).isNotEmpty() -> cautionMat
                    u.id == state.selectedUnitId -> selectedMat
                    else -> finish(u)
                }
                drawUnit(node, u, carcass)
            }
        }
    }

    private fun drawUnit(node: Entity, u: PlacedUnit, carcass: Material) {
        val w = u.item.width; val h = u.item.height; val d = u.item.depth
        box(node, "Carcass_${u.id}", Vector3(w, h, d), Vector3(0f, 0f, 0f), carcass)
        if (u.item.mount == Mount.FREE) return
        val doors = if (w > 0.65f) 2 else 1
        val doorW = (w - 0.006f) / doors
        repeat(doors) { k ->
            val x = -w / 2f + 0.003f + doorW * (k + 0.5f)
            box(node, "Front_${u.id}_$k", Vector3(doorW - 0.004f, h - 0.006f, 0.018f), Vector3(x, 0f, d / 2f + 0.009f), if (carcass === selectedMat || carcass === conflictMat || carcass === cautionMat) carcass else front)
            val hx = if (doors == 1) x + doorW / 2f - 0.04f else if (k == 0) x + doorW / 2f - 0.03f else x - doorW / 2f + 0.03f
            val hy = if (u.item.mount == Mount.WALL) -h / 2f + 0.08f else h / 2f - 0.08f
            box(node, "Handle_${u.id}_$k", Vector3(0.012f, 0.14f, 0.02f), Vector3(hx, hy, d / 2f + 0.028f), handle)
        }
    }

    private fun rebuildMarkers(state: PlumbUiState) {
        clear(markerLayer)
        pulsing.clear(); pulsingAlongWall.clear()
        val floorY = state.room.floorY
        when (state.mode) {
            Mode.INSTALL -> {
                drawInfra(state, floorY)
                drawServices(state, floorY)
                drawInstall(state.plan, state, floorY)
            }
            Mode.DESIGN -> {
                drawInfra(state, floorY)
                drawServices(state, floorY)
                state.selectedUnit?.let { u -> state.room.surface(u.wallId)?.let { drawDimensionGuide(u, it, floorY) } }
            }
            Mode.SCAN -> Unit
        }
    }

    /** Pipes and cables in the wall, each with a translucent keep-out band of the drilling clearance. */
    private fun drawServices(state: PlumbUiState, floorY: Float) {
        val band = InstallPlanner.SERVICE_CLEARANCE_M * 2f
        state.services.forEach { s ->
            val wall = state.room.surface(s.wallId) ?: return@forEach
            val a = wallPoint(wall, s.a.offset, floorY + s.a.height, 0.010f)
            val b = wallPoint(wall, s.b.offset, floorY + s.b.height, 0.010f)
            val dir = (b - a).normalized()
            val up = (wall.normal cross dir).normalized()
            val node = framed(markerLayer, "Service_${s.id}", (a + b) * 0.5f, dir, up, wall.normal)
            val isWater = s.kind == ServiceKind.WATER
            box(node, "ServiceCore_${s.id}", Vector3(s.length, 0.022f, 0.01f), Vector3(0f, 0f, 0f), if (isWater) water else power)
            box(node, "ServiceBand_${s.id}", Vector3(s.length + band, band, 0.002f), Vector3(0f, 0f, -0.004f), if (isWater) waterBand else powerBand)
        }
        val tool = state.serviceTool ?: return
        state.pendingServiceStart?.let { (wallId, p) ->
            val wall = state.room.surface(wallId) ?: return
            val c = wallPoint(wall, p.offset, floorY + p.height, 0.012f)
            val node = framed(markerLayer, "ServiceStart", c, wall.right, wall.up, wall.normal)
            val m = if (tool == ServiceKind.WATER) water else power
            box(node, "ServiceStartDot", Vector3(0.05f, 0.05f, 0.01f), Vector3(0f, 0f, 0f), m)
            pulsing += node
        }
    }

    /**
     * Fittings, guessed zones and the user's "nothing here" notes. Guesses are a faint fill with
     * corner brackets (an area, not a route); traced services stay solid lines drawn on top.
     */
    private fun drawInfra(state: PlumbUiState, floorY: Float) {
        if (state.showGuesses) state.zones.forEach { z ->
            val wall = state.room.surface(z.wallId) ?: return@forEach
            val tier = when { z.confidence >= 0.6f -> 2; z.confidence >= 0.4f -> 1; else -> 0 }
            val water = z.kind == ServiceKind.WATER
            area(wall, z.rect, floorY, 0.004f, "Guess_${z.id}", if (water) guessWater[tier] else guessPower[tier], if (water) guessWaterEdge else guessPowerEdge)
        }
        state.claims.forEach { c ->
            val wall = state.room.surface(c.wallId) ?: return@forEach
            area(wall, c.rect, floorY, 0.006f, "Clear_${c.id}", clearFill, clearEdge)
        }
        state.fixtures.forEach { f ->
            val wall = state.room.surface(f.wallId) ?: return@forEach
            val (w, h) = fixtureSize(f.kind)
            val node = framed(markerLayer, "Fixture_${f.id}", wallPoint(wall, f.point.offset, floorY + f.point.height, 0.012f), wall.right, wall.up, wall.normal)
            box(node, "FixturePlate_${f.id}", Vector3(w, h, 0.012f), Vector3(0f, 0f, 0f), if (f.kind.service == ServiceKind.WATER) water else power)
            outline(node, w + 0.012f, h + 0.012f, fixtureRim, 0.006f)
        }
        val tool = state.clearTool ?: return
        state.pendingClearStart?.takeIf { tool.isNotEmpty() }?.let { (wallId, p) ->
            val wall = state.room.surface(wallId) ?: return
            val node = framed(markerLayer, "ClearStart", wallPoint(wall, p.offset, floorY + p.height, 0.012f), wall.right, wall.up, wall.normal)
            box(node, "ClearStartDot", Vector3(0.05f, 0.05f, 0.01f), Vector3(0f, 0f, 0f), clearEdge)
            pulsing += node
        }
    }

    /** A translucent rectangle on [wall] with corner brackets. */
    private fun area(wall: Surface, r: WallRect, floorY: Float, lift: Float, name: String, fill: Material, edge: Material) {
        val c = wallPoint(wall, (r.start + r.end) / 2f, floorY + (r.bottom + r.top) / 2f, lift)
        val node = framed(markerLayer, name, c, wall.right, wall.up, wall.normal)
        box(node, "${name}_Fill", Vector3(r.width, r.height, 0.002f), Vector3(0f, 0f, 0f), fill)
        val arm = minOf(0.15f, r.width / 3f, r.height / 3f)
        val t = 0.012f
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
            val x = sx * r.width / 2f
            val y = sy * r.height / 2f
            box(node, "${name}_H$sx$sy", Vector3(arm, t, 0.003f), Vector3(x - sx * arm / 2f, y, 0.002f), edge)
            box(node, "${name}_V$sx$sy", Vector3(t, arm, 0.003f), Vector3(x, y - sy * arm / 2f, 0.002f), edge)
        }
    }

    /** Rough real size of each fitting, so the plates are recognisable by shape. */
    private fun fixtureSize(kind: FixtureKind): Pair<Float, Float> = when (kind) {
        FixtureKind.SOCKET -> 0.08f to 0.08f
        FixtureKind.SWITCH -> 0.08f to 0.10f
        FixtureKind.WALL_LIGHT -> 0.14f to 0.06f
        FixtureKind.CONSUMER_UNIT -> 0.30f to 0.40f
        FixtureKind.SINK -> 0.40f to 0.06f
        FixtureKind.TOILET -> 0.36f to 0.10f
        FixtureKind.SHOWER -> 0.10f to 0.10f
        FixtureKind.RADIATOR -> 0.60f to 0.08f
    }

    private fun drawInstall(plan: InstallPlan, state: PlumbUiState, floorY: Float) {
        val step = plan.steps.getOrNull(state.currentStep)
        plan.lines.forEach { l ->
            val wall = state.room.surface(l.wallId) ?: return@forEach
            val active = step?.lineIds?.contains(l.id) == true
            val mid = (l.start + l.end) / 2f
            val p = wallPoint(wall, mid, floorY + l.height, 0.012f)
            val node = framed(markerLayer, "Laser_${l.id}", p, wall.right, wall.up, wall.normal)
            box(node, "LaserBar_${l.id}", Vector3(l.length, if (active) 0.012f else 0.005f, 0.004f), Vector3(0f, 0f, 0f), if (active) laser else laserDim)
            if (active) {
                val holder = Entity().apply { setName("LaserGlowHolder_${l.id}") }
                node.addChild(holder)
                box(holder, "LaserGlow_${l.id}", Vector3(l.length + 0.2f, 0.05f, 0.002f), Vector3(0f, 0f, -0.003f), laserDim)
                pulsingAlongWall += holder
            }
        }
        plan.drills.forEach { d ->
            val wall = state.room.surface(d.wallId) ?: return@forEach
            val active = step?.drillIds?.contains(d.id) == true
            val p = wallPoint(wall, d.offset, floorY + d.height, 0.016f)
            val node = framed(markerLayer, "Drill_${d.id}", p, wall.right, wall.up, wall.normal)
            val m = if (active) drill else drillDim
            val cross = Entity().apply { setName("DrillCross_${d.id}") }
            node.addChild(cross)
            val arm = if (active) 0.12f else 0.07f
            val t = if (active) 0.012f else 0.006f
            box(cross, "DrillH_${d.id}", Vector3(arm, t, 0.004f), Vector3(0f, 0f, 0f), m)
            box(cross, "DrillV_${d.id}", Vector3(t, arm, 0.004f), Vector3(0f, 0f, 0f), m)
            if (active) box(cross, "DrillHalo_${d.id}", Vector3(0.05f, 0.05f, 0.002f), Vector3(0f, 0f, -0.002f), drillDim)
            if (d.unsafe) {
                // Traced hazard: full amber frame around the cross, always pulsing.
                val f = 0.11f; val t2 = 0.008f
                val warn = if (active) drillWarn else drillWarnDim
                box(cross, "DrillWarnT_${d.id}", Vector3(f, t2, 0.004f), Vector3(0f, f / 2f, 0.002f), warn)
                box(cross, "DrillWarnB_${d.id}", Vector3(f, t2, 0.004f), Vector3(0f, -f / 2f, 0.002f), warn)
                box(cross, "DrillWarnL_${d.id}", Vector3(t2, f, 0.004f), Vector3(-f / 2f, 0f, 0.002f), warn)
                box(cross, "DrillWarnR_${d.id}", Vector3(t2, f, 0.004f), Vector3(f / 2f, 0f, 0.002f), warn)
            } else if (d.suspicious) {
                // Guessed zone only: four pale corner ticks (a broken frame), so a guess never looks measured.
                val f = 0.12f; val arm = 0.03f; val t2 = 0.006f
                for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                    val x = sx * f / 2f; val y = sy * f / 2f
                    box(cross, "DrillGuessH_${d.id}_$sx$sy", Vector3(arm, t2, 0.004f), Vector3(x - sx * arm / 2f, y, 0.002f), drillGuess)
                    box(cross, "DrillGuessV_${d.id}_$sx$sy", Vector3(t2, arm, 0.004f), Vector3(x, y - sy * arm / 2f, 0.002f), drillGuess)
                }
            }
            if (active || d.unsafe) pulsing += cross
        }
    }

    private fun drawDimensionGuide(u: PlacedUnit, wall: Surface, floorY: Float) {
        val y = floorY + u.bottom + u.item.height / 2f
        val start = wall.usableStart
        val len = u.left - start
        if (len > 0.01f) {
            val p = wallPoint(wall, start + len / 2f, y, 0.01f)
            val node = framed(markerLayer, "DimLine", p, wall.right, wall.up, wall.normal)
            box(node, "DimBar", Vector3(len, 0.004f, 0.004f), Vector3(0f, 0f, 0f), guide)
            box(node, "DimTickL", Vector3(0.004f, 0.06f, 0.004f), Vector3(-len / 2f, 0f, 0f), guide)
            box(node, "DimTickR", Vector3(0.004f, 0.06f, 0.004f), Vector3(len / 2f, 0f, 0f), guide)
        }
        if (u.bottom > 0.02f) {
            val p = wallPoint(wall, u.offset, floorY + u.bottom / 2f, 0.01f)
            val node = framed(markerLayer, "DimHeight", p, wall.right, wall.up, wall.normal)
            box(node, "DimHBar", Vector3(0.004f, u.bottom, 0.004f), Vector3(0f, 0f, 0f), guide)
        }
    }

    /** Tracking-space point on [wall] at along-offset [offset], absolute height [y], lifted [lift] off the wall. */
    private fun wallPoint(wall: Surface, offset: Float, y: Float, lift: Float): Vec3 {
        val base = wall.center + wall.right * offset
        return Vec3(base.x, y, base.z) + wall.normal * lift
    }

    /** Label center height above the unit top; clears the label's own half-height. */
    private val LABEL_GAP_M = 0.18f

    /** Anchor for the dimension label attachment: above the selected unit, tracking space. */
    fun labelPose(state: PlumbUiState): Pair<Vec3, Quat>? {
        val u = state.selectedUnit ?: return null
        val wall = state.room.surface(u.wallId) ?: return null
        val pose = LayoutEngine.pose(u, wall, state.room.floorY)
        val p = pose.center + wall.up * (u.item.height / 2f + LABEL_GAP_M) + wall.normal * (u.item.depth / 2f)
        return p to Quat.fromBasis(wall.right, wall.up, wall.normal)
    }

    /**
     * Keeps one invisible, depth-writing copy of each real furniture mesh in the scene, so virtual
     * content behind a sofa or table is hidden by it. Anchors whose mesh did not change are kept.
     */
    fun syncOccluders(meshes: List<RawMesh>) {
        if (closed) return
        val live = meshes.associateBy { it.id }
        occluders.keys.filter { it !in live }.forEach { dropOccluder(it) }
        live.values.forEach { m ->
            val key = occluderKey(m)
            if (occluders[m.id]?.key == key) return@forEach
            dropOccluder(m.id)
            val positions = m.vertices.map { Vector3(it.x, it.y, it.z) }
            val normals = List(positions.size) { Vector3(0f, 1f, 0f) }
            val mesh = runCatching {
                MeshResource.createWithMeshModel(MeshModel(positions, m.indices, normals), name = "plumb_occluder_${m.id.hashCode()}")
                    .also { it.toGlobal() }
            }.getOrElse { return@forEach }
            val e = Entity().apply { setName("Occluder_${m.id.takeLast(6)}") }
            occluderLayer.addChild(e)
            transform(e).apply {
                setPosition(Vector3(m.position.x, m.position.y, m.position.z))
                setQuaternion(SdkQuat(m.rotation.x, m.rotation.y, m.rotation.z, m.rotation.w))
            }
            e.components.set(ModelComponent(mesh, occluderMat))
            e.components.set(DrawOrderGroupComponent(drawOrder, ORDER_OCCLUDER))
            occluders[m.id] = Occluder(e, mesh, key)
        }
    }

    private fun dropOccluder(id: String) {
        val o = occluders.remove(id) ?: return
        if (o.entity.valid) o.entity.destroy()
        o.mesh.close()
    }

    private fun occluderKey(m: RawMesh): Int {
        var h = m.indices.size * 31 + m.vertices.size
        h = h * 31 + m.position.hashCode()
        val step = (m.vertices.size / 16).coerceAtLeast(1)
        for (i in m.vertices.indices step step) h = h * 31 + m.vertices[i].hashCode()
        return h
    }

    override fun close() {
        if (closed) return
        closed = true
        wallByEntity.clear(); unitByEntity.clear(); wallHighlights.clear(); pulsing.clear(); pulsingAlongWall.clear()
        occluders.keys.toList().forEach { dropOccluder(it) }
        if (root.valid) root.destroy()
        roomResources.asReversed().forEach { it.close() }
        roomResources.clear()
        resources.asReversed().forEach { it.close() }
        resources.clear()
    }

    // ---- helpers ----

    private fun framed(parent: Entity, name: String, center: Vec3, right: Vec3, up: Vec3, normal: Vec3): Entity {
        val e = Entity().apply { setName(name) }
        parent.addChild(e)
        val q = Quat.fromBasis(right, up, normal)
        transform(e).apply {
            setPosition(Vector3(center.x, center.y, center.z))
            setQuaternion(SdkQuat(q.x, q.y, q.z, q.w))
        }
        return e
    }

    private fun box(parent: Entity, name: String, size: Vector3, offset: Vector3, material: Material): Entity {
        val e = Entity().apply { setName(name) }
        parent.addChild(e)
        e.components.set(ModelComponent(unitBox, material))
        e.components.set(DrawOrderGroupComponent(drawOrder, ORDER_CONTENT))
        transform(e).apply {
            setPosition(offset)
            setScaleVector(size)
        }
        return e
    }

    private fun outline(parent: Entity, w: Float, h: Float, m: Material, t: Float) {
        box(parent, parent.getName() + "_T", Vector3(w, t, t), Vector3(0f, h / 2f, 0.006f), m)
        box(parent, parent.getName() + "_B", Vector3(w, t, t), Vector3(0f, -h / 2f, 0.006f), m)
        box(parent, parent.getName() + "_L", Vector3(t, h, t), Vector3(-w / 2f, 0f, 0.006f), m)
        box(parent, parent.getName() + "_R", Vector3(t, h, t), Vector3(w / 2f, 0f, 0.006f), m)
    }

    private fun clear(layer: Entity) {
        layer.getChildren().forEach { if (it.valid) it.destroy() }
    }

    private fun finish(u: PlacedUnit): Material = when (u.item.finish) {
        Finish.OAK -> oak
        Finish.WHITE -> white
        Finish.GRAPHITE -> graphite
    }

    /** Writes depth, shows nothing: the camera view (passthrough) stays visible where it draws. */
    private fun occluderMaterial(): UnlitMaterial = own(UnlitMaterial.create(OCCLUDER_BLENDING)).apply {
        setBaseColor(OCCLUDER_COLOR)
        if (OCCLUDER_BLENDING != BlendingMode.OPAQUE) setOpacity(OCCLUDER_ALPHA)
        setDepthWrite(true)
        setDepthTest(true)
    }

    private fun unlit(c: Color4, opacity: Float = 1f): UnlitMaterial = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
        setBaseColor(c)
        setOpacity(opacity)
        // Solid lines and marks write depth like opaque surfaces; translucent tints do not.
        setDepthWrite(opacity >= 1f)
        setDepthTest(true)
    }

    /**
     * Solid-looking but in the transparent pass (opacity 1, depth written) so draw-order groups
     * apply: it must draw after the occluders to be hidden behind real furniture.
     */
    private fun pbr(c: Color4, roughness: Float): PhysicallyBasedMaterial = own(PhysicallyBasedMaterial.create(BlendingMode.TRANSPARENT)).apply {
        setOpacity(1f)
        setDepthWrite(true)
        setDepthTest(true)
        setBaseColor(c)
        setRoughness(roughness)
        setMetallic(0f)
    }

    private fun <T : Resource> ownRoom(resource: T): T {
        roomResources.add(resource)
        resource.toGlobal()
        return resource
    }

    private fun <T : Resource> own(resource: T): T {
        resources.add(resource)
        resource.toGlobal()
        return resource
    }

    private fun transform(entity: Entity): TransformComponent =
        checkNotNull(entity.components.get<TransformComponent>()) { "Missing TransformComponent on " + entity.getName() }
}

private const val FLOOR_PAD_SIZE = 30f
private const val FLOOR_PAD_THICKNESS = 0.02f
private const val FLOOR_PAD_TINT = 12f
