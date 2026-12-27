package dev.plumb.app.ui.plumb.scene

import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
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
import dev.plumb.app.domain.layout.LayoutEngine
import dev.plumb.app.domain.layout.Mount
import dev.plumb.app.domain.layout.PlacedUnit
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.Surface
import dev.plumb.app.ui.plumb.Mode
import dev.plumb.app.ui.plumb.PlumbUiState
import kotlin.math.sin

/**
 * Owns every Entity and resource of the room overlay, the placed units and the install
 * markers. All children of [tracking] use platform tracking-space coordinates.
 * Main thread only; [close] destroys Entities before resources.
 */
internal class RoomScene : AutoCloseable {
    private val resources = mutableListOf<Resource>()
    private var closed = false

    val root = Entity().apply { setName("Plumb_Root") }
    /** Frame equal to the platform tracking space, expressed under [root]. */
    val tracking = Entity().apply { setName("Plumb_Tracking") }
    private val roomLayer = Entity().apply { setName("Plumb_Room") }
    private val unitLayer = Entity().apply { setName("Plumb_Units") }
    private val markerLayer = Entity().apply { setName("Plumb_Markers") }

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
    private lateinit var oak: PhysicallyBasedMaterial
    private lateinit var white: PhysicallyBasedMaterial
    private lateinit var graphite: PhysicallyBasedMaterial
    private lateinit var front: PhysicallyBasedMaterial
    private lateinit var handle: PhysicallyBasedMaterial
    private lateinit var selectedMat: PhysicallyBasedMaterial
    private lateinit var conflictMat: PhysicallyBasedMaterial
    private lateinit var ghost: UnlitMaterial
    private lateinit var ghostActive: UnlitMaterial
    private lateinit var laser: UnlitMaterial
    private lateinit var laserDim: UnlitMaterial
    private lateinit var drill: UnlitMaterial
    private lateinit var drillDim: UnlitMaterial
    private lateinit var drillWarn: UnlitMaterial
    private lateinit var drillWarnDim: UnlitMaterial
    private lateinit var water: UnlitMaterial
    private lateinit var waterBand: UnlitMaterial
    private lateinit var power: UnlitMaterial
    private lateinit var powerBand: UnlitMaterial
    private lateinit var guide: UnlitMaterial
    private lateinit var unitBox: MeshResource

    fun build(trackingPosition: Vector3, trackingRotation: SdkQuat) {
        root.addChild(tracking)
        transform(tracking).apply {
            setPosition(trackingPosition)
            setQuaternion(trackingRotation)
        }
        tracking.addChild(roomLayer)
        tracking.addChild(unitLayer)
        tracking.addChild(markerLayer)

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
        oak = pbr(Color4(0.72f, 0.55f, 0.38f, 1f), 0.6f)
        white = pbr(Color4(0.93f, 0.93f, 0.91f, 1f), 0.45f)
        graphite = pbr(Color4(0.25f, 0.27f, 0.3f, 1f), 0.5f)
        front = pbr(Color4(0.97f, 0.97f, 0.96f, 1f), 0.35f)
        handle = pbr(Color4(0.15f, 0.15f, 0.16f, 1f), 0.3f).apply { setMetallic(0.8f) }
        selectedMat = pbr(Color4(0.55f, 0.85f, 1f, 1f), 0.4f).apply { setEmissiveColor(Color4(0.05f, 0.25f, 0.4f, 1f)) }
        conflictMat = pbr(Color4(1f, 0.45f, 0.4f, 1f), 0.5f).apply { setEmissiveColor(Color4(0.35f, 0.04f, 0.02f, 1f)) }
        ghost = unlit(Color4(0.85f, 0.9f, 1f, 1f), 0.18f)
        ghostActive = unlit(Color4(0.4f, 0.85f, 1f, 1f), 0.45f)
        laser = unlit(Color4(0.2f, 1f, 0.35f, 1f))
        laserDim = unlit(Color4(0.2f, 1f, 0.35f, 1f), 0.25f)
        drill = unlit(Color4(1f, 0.15f, 0.15f, 1f))
        drillDim = unlit(Color4(1f, 0.3f, 0.3f, 1f), 0.3f)
        guide = unlit(Color4(0.3f, 0.85f, 1f, 1f))
        drillWarn = unlit(Color4(1f, 0.7f, 0.05f, 1f))
        drillWarnDim = unlit(Color4(1f, 0.7f, 0.05f, 1f), 0.35f)
        water = unlit(Color4(0.15f, 0.55f, 1f, 1f))
        waterBand = unlit(Color4(0.15f, 0.55f, 1f, 1f), 0.16f)
        power = unlit(Color4(1f, 0.78f, 0.1f, 1f))
        powerBand = unlit(Color4(1f, 0.78f, 0.1f, 1f), 0.16f)
        unitBox = own(MeshResource.createBox(Vector3(1f, 1f, 1f), 0f))
    }

    /** Wall id if [e] is a tappable wall surface. */
    fun wallIdOf(e: Entity?): String? = e?.let { wallByEntity[it] }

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
    fun sync(state: PlumbUiState) {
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
        val markersKey = listOf(state.mode, state.plan, state.currentStep, state.room, state.selectedUnitId, state.units, state.services, state.pendingServiceStart)
        if (markersKey != shownMarkersKey) {
            rebuildMarkers(state)
            shownMarkersKey = markersKey
        }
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
        wallByEntity.clear()
        wallHighlights.clear()
        room.walls.forEachIndexed { i, w ->
            val node = framed(roomLayer, "Wall_$i", w.center, w.right, w.up, w.normal)
            node.components.set(CollisionComponent(listOf(own(ShapeResource.createBox(Vector3(w.width, w.height, 0.04f)))), physics))
            node.components.set(InteractableComponent())
            box(node, "WallTint_$i", Vector3(w.width, w.height, 0.002f), Vector3(0f, 0f, 0.004f), wallTint)
            val hl = box(node, "WallSelected_$i", Vector3(w.width, w.height, 0.002f), Vector3(0f, 0f, 0.006f), wallSelectedTint)
            hl.enabled = false
            outline(node, w.width, w.height, edge, 0.006f)
            wallByEntity[node] = w.id
            wallHighlights[w.id] = hl
        }
        room.openings.forEachIndexed { i, o ->
            val node = framed(roomLayer, "Opening_$i", o.center, o.right, o.up, o.normal)
            box(node, "OpeningTint_$i", Vector3(o.width, o.height, 0.002f), Vector3(0f, 0f, 0.01f), openingTint)
            outline(node, o.width, o.height, openingEdge, 0.008f)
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
                    state.conflictsFor(u.id).isNotEmpty() -> conflictMat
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
            box(node, "Front_${u.id}_$k", Vector3(doorW - 0.004f, h - 0.006f, 0.018f), Vector3(x, 0f, d / 2f + 0.009f), if (carcass === selectedMat || carcass === conflictMat) carcass else front)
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
                drawServices(state, floorY)
                drawInstall(state.plan, state, floorY)
            }
            Mode.DESIGN -> {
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
                // Hazard: amber frame around the cross, always pulsing, so it reads against pipes and cables.
                val f = 0.11f; val t2 = 0.008f
                val warn = if (active) drillWarn else drillWarnDim
                box(cross, "DrillWarnT_${d.id}", Vector3(f, t2, 0.004f), Vector3(0f, f / 2f, 0.002f), warn)
                box(cross, "DrillWarnB_${d.id}", Vector3(f, t2, 0.004f), Vector3(0f, -f / 2f, 0.002f), warn)
                box(cross, "DrillWarnL_${d.id}", Vector3(t2, f, 0.004f), Vector3(-f / 2f, 0f, 0.002f), warn)
                box(cross, "DrillWarnR_${d.id}", Vector3(t2, f, 0.004f), Vector3(f / 2f, 0f, 0.002f), warn)
            }
            if (active || d.unsafe) pulsing += cross
        }
    }

    private fun drawDimensionGuide(u: PlacedUnit, wall: Surface, floorY: Float) {
        val y = floorY + u.bottom + u.item.height / 2f
        val start = -wall.width / 2f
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

    override fun close() {
        if (closed) return
        closed = true
        wallByEntity.clear(); unitByEntity.clear(); wallHighlights.clear(); pulsing.clear(); pulsingAlongWall.clear()
        if (root.valid) root.destroy()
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

    private fun unlit(c: Color4, opacity: Float = 1f): UnlitMaterial = own(UnlitMaterial.create()).apply {
        setBaseColor(c)
        if (opacity < 1f) {
            setBlendingMode(BlendingMode.TRANSPARENT)
            setOpacity(opacity)
            setDepthWrite(false)
        }
    }

    private fun pbr(c: Color4, roughness: Float): PhysicallyBasedMaterial = own(PhysicallyBasedMaterial.create()).apply {
        setBaseColor(c)
        setRoughness(roughness)
        setMetallic(0f)
    }

    private fun <T : Resource> own(resource: T): T {
        resources.add(resource)
        resource.toGlobal()
        return resource
    }

    private fun transform(entity: Entity): TransformComponent =
        checkNotNull(entity.components.get<TransformComponent>()) { "Missing TransformComponent on " + entity.getName() }
}
