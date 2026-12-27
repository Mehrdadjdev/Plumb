package dev.plumb.app.data.room

import dev.plumb.app.domain.model.RawPlane
import kotlinx.coroutines.flow.StateFlow

/** Scan lifecycle as the UI needs it. */
enum class ScanStatus { IDLE, NEEDS_PERMISSION, SCANNING, READY, UNAVAILABLE }

/** Detected room planes, in tracking space. */
interface RoomScanRepository {
    val planes: StateFlow<List<RawPlane>>
    val status: StateFlow<ScanStatus>
    fun start()
    fun stop()
}
