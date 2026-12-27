package dev.plumb.app.data.room

import android.util.Log
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.plane.PlaneAnchor
import com.pico.spatial.sense.plane.PlaneOrientation
import com.pico.spatial.sense.plane.PlaneTrackingManager
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Plane detection through the public PICO sense API (requires the
 * com.picovr.permission.SPATIAL_DATA runtime permission and a Stage).
 */
class PicoRoomScanRepository : RoomScanRepository {
    private val _planes = MutableStateFlow<List<RawPlane>>(emptyList())
    private val _status = MutableStateFlow(ScanStatus.IDLE)
    override val planes: StateFlow<List<RawPlane>> = _planes.asStateFlow()
    override val status: StateFlow<ScanStatus> = _status.asStateFlow()
    private var subscription: Cancellable? = null

    override fun start() {
        if (subscription != null) return
        runCatching {
            PlaneTrackingManager.start()
            subscription = PlaneTrackingManager.subscribeAnchorUpdate { update ->
                val raw = update.anchor.toRaw()
                when (update.event) {
                    AnchorUpdate.Event.REMOVED -> _planes.update { list -> list.filterNot { it.id == raw.id } }
                    else -> _planes.update { list -> list.filterNot { it.id == raw.id } + raw }
                }
                _status.value = ScanStatus.READY
            }
            _status.value = ScanStatus.SCANNING
            Log.i(TAG, "plane tracking started state=${PlaneTrackingManager.state}")
        }.onFailure {
            Log.e(TAG, "plane tracking unavailable", it)
            _status.value = ScanStatus.UNAVAILABLE
        }
    }

    override fun stop() {
        subscription?.cancel()
        subscription = null
        runCatching { PlaneTrackingManager.stop() }
        if (_status.value != ScanStatus.NEEDS_PERMISSION) _status.value = ScanStatus.IDLE
    }

    fun markPermissionMissing() {
        _status.value = ScanStatus.NEEDS_PERMISSION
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

    private companion object {
        const val TAG = "Plumb"
    }
}
