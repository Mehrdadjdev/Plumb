package dev.plumb.app.data.room

import dev.plumb.app.domain.model.RawMesh
import dev.plumb.app.domain.model.RawPlane
import kotlinx.coroutines.flow.StateFlow

/** Scan lifecycle as the UI needs it. */
enum class ScanStatus { IDLE, NEEDS_PERMISSION, SCANNING, READY, UNAVAILABLE }

/** Detected room planes and wall/window meshes, in tracking space. */
interface RoomScanRepository {
    val planes: StateFlow<List<RawPlane>>
    val meshes: StateFlow<List<RawMesh>>
    /** Furniture and object parts of the environment mesh, used to hide virtual content behind them. */
    val occluders: StateFlow<List<RawMesh>>
    val status: StateFlow<ScanStatus>
    fun start()
    fun stop()
}
