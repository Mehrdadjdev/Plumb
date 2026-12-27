package dev.plumb.app.ui.plumb

import kotlinx.coroutines.launch

import dev.plumb.app.platform.ai.NoInterpreter

import dev.plumb.app.platform.ai.CommandInterpreter

import dev.plumb.app.platform.ai.ClaudeInterpreter

import dev.plumb.app.BuildConfig

import dev.plumb.app.domain.room.ManualRoom

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.plumb.app.data.catalog.CatalogRepository
import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.data.layout.LayoutRepository
import dev.plumb.app.data.layout.NoLayoutRepository
import dev.plumb.app.data.layout.PrefsLayoutRepository
import dev.plumb.app.domain.model.SavedLayout
import dev.plumb.app.data.room.PicoRoomScanRepository
import dev.plumb.app.data.room.RoomScanRepository
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.room.RoomBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import dev.plumb.app.platform.audio.ToneSoundPlayer
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import dev.plumb.app.domain.model.RawMesh
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update

/** Owns screen state; translates repository updates and user intents into [reduce] calls. */
@OptIn(FlowPreview::class)
class PlumbViewModel(
    private val roomScan: RoomScanRepository,
    catalog: CatalogRepository,
    private val layouts: LayoutRepository = NoLayoutRepository,
    private val sounds: SoundPlayer = NoSound,
    private val interpreter: CommandInterpreter = NoInterpreter,
) : ViewModel() {
    /** Saved layout waiting for its walls to be detected; applied once. */
    private var pendingRestore: SavedLayout? = layouts.load()?.takeUnless { it.isEmpty }
    private val launchPoint = MutableStateFlow<Vec3?>(null)

    /** Real furniture meshes that hide virtual content behind them (rendering only, not layout state). */
    val occluders: StateFlow<List<RawMesh>> = roomScan.occluders
        .debounce(OCCLUDER_DEBOUNCE_MS)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _uiState = MutableStateFlow(PlumbUiState(catalog = catalog.items, selectedItemId = catalog.items.firstOrNull()?.id))
    val uiState: StateFlow<PlumbUiState> = _uiState.asStateFlow()

    init {
        // Hand-drawn walls come back at once: they don't wait for a scan (there may never be one).
        pendingRestore?.takeIf { it.manualWalls.isNotEmpty() }?.let { saved ->
            _uiState.update { it.copy(manualWalls = saved.manualWalls, nextManualWallNumber = saved.nextManualWallNumber) }
        }
        val manualWalls = _uiState.map { it.manualWalls }.distinctUntilChanged()
        combine(roomScan.planes, roomScan.meshes, launchPoint, manualWalls) { planes, meshes, at, manual ->
            Triple(planes + ManualRoom.planes(manual, planes), meshes, at)
        }
            .debounce(ROOM_DEBOUNCE_MS)
            .map { (planes, meshes, at) -> RoomBuilder.build(planes, meshes, listOfNotNull(at)) }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()
            .onEach { room ->
                Log.i(
                    TAG,
                    "ROOM walls=${room.walls.size} openings=${room.openings.size} curves=${room.curves.size} " +
                        "niches=${room.niches.size} shelves=${room.shelves.size} floorY=${"%.2f".format(room.floorY)}",
                )
                room.surfaces.forEach { w ->
                    Log.d(TAG, "SURF ${w.kind} ${w.id.takeLast(4)} w=${"%.2f".format(w.width)} h=${"%.2f".format(w.height)} c=(${"%.2f".format(w.center.x)},${"%.2f".format(w.center.y)},${"%.2f".format(w.center.z)}) n=(${"%.2f".format(w.normal.x)},${"%.2f".format(w.normal.y)},${"%.2f".format(w.normal.z)}) inset=${w.insetStart}/${w.insetEnd}")
                }
                onEvent(PlumbEvent.RoomUpdated(room))
                pendingRestore?.takeIf { room.walls.isNotEmpty() }?.let {
                    pendingRestore = null
                    onEvent(PlumbEvent.RestoreLayout(it))
                }
            }
            .launchIn(viewModelScope)
        uiState
            .map { it.toSaved() }
            .distinctUntilChanged()
            .debounce(SAVE_DEBOUNCE_MS)
            .onEach { saved ->
                // New work supersedes a saved layout whose walls never came back.
                // Hand-drawn walls are put back at startup, so they alone don't count as new work.
                if (pendingRestore != null && saved.hasWork) pendingRestore = null
                if (pendingRestore == null) layouts.save(saved)
            }
            .launchIn(viewModelScope)
        roomScan.status.onEach { onEvent(PlumbEvent.ScanStatusChanged(it)) }.launchIn(viewModelScope)
        if (interpreter.available) onEvent(PlumbEvent.SetSmart(true))
    }

    /**
     * Where the user stood when the app opened (tracking space). Walls face the side they can be
     * seen from this point; it is the only viewpoint the app can read (camera-anchored poses are
     * not readable from the scene graph).
     */
    fun onLaunchPoint(p: Vec3) {
        launchPoint.value = p
        onEvent(PlumbEvent.LaunchFloor(p))
    }

    fun onEvent(event: PlumbEvent) {
        if (event !is PlumbEvent.RoomUpdated && event !is PlumbEvent.ScanStatusChanged) Log.i(TAG, "event=$event")
        if (event is PlumbEvent.PermissionResult) {
            if (event.granted) roomScan.start() else (roomScan as? PicoRoomScanRepository)?.markPermissionMissing()
        }
        val old = _uiState.value
        _uiState.update { reduce(it, event) }
        val now = _uiState.value
        soundCueFor(old, now, event)?.let { sounds.play(it) }
        // The rules didn't understand: ask Claude, then apply its answer (ignored if the user moved on).
        val heard = now.assistant.thinkingAbout
        if (event is PlumbEvent.Say && heard != null) {
            viewModelScope.launch {
                val result = interpreter.interpret(now, heard)
                onEvent(PlumbEvent.Interpreted(heard, result))
            }
        }
    }

    override fun onCleared() {
        roomScan.stop()
        sounds.release()
    }

    companion object {
        const val TAG = "Plumb"
        private const val ROOM_DEBOUNCE_MS = 400L
        private const val SAVE_DEBOUNCE_MS = 500L
        private const val OCCLUDER_DEBOUNCE_MS = 700L
        val Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
                PlumbViewModel(
                    PicoRoomScanRepository(), LocalCatalogRepository(), PrefsLayoutRepository(app), ToneSoundPlayer(),
                    interpreter = BuildConfig.ANTHROPIC_API_KEY.takeIf { it.isNotBlank() }
                        ?.let { ClaudeInterpreter(it, BuildConfig.CLAUDE_MODEL) } ?: NoInterpreter,
                )
            }
        }
    }
}
