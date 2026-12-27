package dev.plumb.app.data.room

import android.util.Log
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.mesh.MeshAnchor
import com.pico.spatial.sense.mesh.MeshTrackingManager
import com.pico.spatial.sense.plane.PlaneAnchor
import com.pico.spatial.sense.plane.PlaneOrientation
import com.pico.spatial.sense.plane.PlaneTrackingManager
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawMesh
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.room.Occluders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plane and mesh tracking through the public PICO sense API (requires the
 * com.picovr.permission.SPATIAL_DATA runtime permission and a Stage).
 *
 * Events update the sets incrementally; after each burst, and every [RESYNC_MS], the full
 * platform snapshot replaces them, so anchors from an earlier tracking session cannot stay.
 */
class PicoRoomScanRepository : RoomScanRepository {
    private val _planes = MutableStateFlow<List<RawPlane>>(emptyList())
    private val _meshes = MutableStateFlow<List<RawMesh>>(emptyList())
    private val _occluders = MutableStateFlow<List<RawMesh>>(emptyList())
    private val _status = MutableStateFlow(ScanStatus.IDLE)
    override val planes: StateFlow<List<RawPlane>> = _planes.asStateFlow()
    override val meshes: StateFlow<List<RawMesh>> = _meshes.asStateFlow()
    override val occluders: StateFlow<List<RawMesh>> = _occluders.asStateFlow()
    override val status: StateFlow<ScanStatus> = _status.asStateFlow()

    private val planeSet = AnchorSet<RawPlane> { it.id }
    private val meshSet = AnchorSet<RawMesh> { it.id }
    private val occluderSet = AnchorSet<RawMesh> { it.id }
    private var scope: CoroutineScope? = null
    private var planeSub: Cancellable? = null
    private var meshSub: Cancellable? = null
    private var planeResync: Job? = null
    private var meshResync: Job? = null

    override fun start() {
        if (planeSub != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scope = it }
        runCatching {
            PlaneTrackingManager.start()
            planeSub = PlaneTrackingManager.subscribeAnchorUpdate { update ->
                val id = update.anchor.anchorUUID.toString()
                _planes.value = when (update.event) {
                    AnchorUpdate.Event.REMOVED -> planeSet.remove(id)
                    else -> runCatching { planeSet.upsert(update.anchor.toRaw()) }.getOrElse { planeSet.snapshot() }
                }
                _status.value = ScanStatus.READY
                planeResync = s.debounced(planeResync) { resyncPlanes() }
            }
            _status.value = ScanStatus.SCANNING
            Log.i(TAG, "plane tracking started state=${PlaneTrackingManager.state}")
        }.onFailure {
            Log.e(TAG, "plane tracking unavailable", it)
            _status.value = ScanStatus.UNAVAILABLE
            return
        }
        runCatching {
            MeshTrackingManager.start()
            meshSub = MeshTrackingManager.subscribeAnchorUpdate { update ->
                val id = update.anchor.anchorUUID.toString()
                when (update.event) {
                    AnchorUpdate.Event.REMOVED -> {
                        _meshes.value = meshSet.remove(id)
                        _occluders.value = occluderSet.remove(id)
                    }
                    else -> {
                        update.anchor.toRawOrNull()?.let { _meshes.value = meshSet.upsert(it) }
                        val occ = update.anchor.toOccluderOrNull()
                        _occluders.value = if (occ != null) occluderSet.upsert(occ) else occluderSet.remove(id)
                    }
                }
                meshResync = s.debounced(meshResync) { resyncMeshes() }
            }
            Log.i(TAG, "mesh tracking started state=${MeshTrackingManager.state}")
        }.onFailure { Log.w(TAG, "mesh tracking unavailable; using planes only", it) }
        s.launch {
            while (isActive) {
                delay(RESYNC_MS)
                resyncPlanes()
                resyncMeshes()
            }
        }
    }

    override fun stop() {
        planeSub?.cancel(); planeSub = null
        meshSub?.cancel(); meshSub = null
        scope?.cancel(); scope = null
        runCatching { PlaneTrackingManager.stop() }
        runCatching { MeshTrackingManager.stop() }
        if (_status.value != ScanStatus.NEEDS_PERMISSION) _status.value = ScanStatus.IDLE
    }

    fun markPermissionMissing() {
        _status.value = ScanStatus.NEEDS_PERMISSION
    }

    private suspend fun resyncPlanes() {
        runCatching { PlaneTrackingManager.loadAllAnchors() }
            .onSuccess { all ->
                val before = _planes.value.map { it.id }.toSet()
                val fresh = planeSet.replaceAll(all.map { it.toRaw() })
                val dropped = before - fresh.map { it.id }.toSet()
                if (dropped.isNotEmpty()) Log.i(TAG, "resync dropped ${dropped.size} stale plane(s)")
                _planes.value = fresh
            }
            .onFailure { Log.w(TAG, "plane resync failed", it) }
    }

    private suspend fun resyncMeshes() {
        if (meshSub == null) return
        runCatching { MeshTrackingManager.loadAllAnchors() }
            .onSuccess { all ->
                _meshes.value = meshSet.replaceAll(all.mapNotNull { it.toRawOrNull() })
                _occluders.value = occluderSet.replaceAll(all.mapNotNull { it.toOccluderOrNull() })
                val labels = all.flatMap { a -> runCatching { a.semantics.map { it.name } }.getOrDefault(emptyList()) }
                    .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(8)
                Log.i(TAG, "mesh resync anchors=${all.size} occluders=${_occluders.value.size} " +
                    "tris=${_occluders.value.sumOf { it.indices.size / 3 }} labels=$labels")
            }
            .onFailure { Log.w(TAG, "mesh resync failed", it) }
    }

    private fun CoroutineScope.debounced(previous: Job?, block: suspend () -> Unit): Job {
        previous?.cancel()
        return launch {
            delay(BURST_QUIET_MS)
            block()
        }
    }

    private fun PlaneAnchor.toRaw(): RawPlane {
        val p = transform.position
        val q = transform.rotation.toQuat()
        return RawPlane(
            id = anchorUUID.toString(),
            semantic = semantics.name,
            facing = when (planeOrientation) {
                PlaneOrientation.VERTICAL -> PlaneFacing.VERTICAL
                PlaneOrientation.HORIZONTAL_UPWARD -> PlaneFacing.HORIZONTAL_UP
                PlaneOrientation.HORIZONTAL_DOWNWARD -> PlaneFacing.HORIZONTAL_DOWN
                else -> PlaneFacing.UNKNOWN
            },
            position = Vec3(p.x, p.y, p.z),
            rotation = Quat(q.x, q.y, q.z, q.w),
            localVertices = vertices.map { Vec3(it.x, it.y, it.z) },
        )
    }

    /** Only wall, window and door meshes are kept: they are all the room builder reads. */
    private fun MeshAnchor.toRawOrNull(): RawMesh? = runCatching {
        val label = semantics.groupingBy { it.name }.eachCount().maxByOrNull { it.value }?.key ?: return null
        if (label !in MESH_LABELS) return null
        val p = transform.position
        val q = transform.rotation.toQuat()
        RawMesh(
            id = anchorUUID.toString(),
            label = label,
            position = Vec3(p.x, p.y, p.z),
            rotation = Quat(q.x, q.y, q.z, q.w),
            vertices = vertices.map { Vec3(it.x, it.y, it.z) },
            indices = indices.toList(),
        )
    }.getOrNull()

    /** The furniture triangles of this mesh chunk, compacted; null when it has none. */
    private fun MeshAnchor.toOccluderOrNull(): RawMesh? = runCatching {
        val labels = semantics.map { it.name }
        val tris = Occluders.triangles(indices.toList(), labels)
        val (verts, idx) = Occluders.compact(vertices.map { Vec3(it.x, it.y, it.z) }, tris) ?: return null
        val p = transform.position
        val q = transform.rotation.toQuat()
        RawMesh(anchorUUID.toString(), OCCLUDER_LABEL, Vec3(p.x, p.y, p.z), Quat(q.x, q.y, q.z, q.w), verts, idx)
    }.getOrNull()

    private companion object {
        const val TAG = "Plumb"
        const val BURST_QUIET_MS = 1200L
        const val RESYNC_MS = 15_000L
        val MESH_LABELS = setOf("WALL", "WINDOW", "DOOR")
        const val OCCLUDER_LABEL = "OCCLUDER"
    }
}
