package dev.plumb.app.ui.plumb

import dev.plumb.app.platform.ai.DebugSayReceiver

import dev.plumb.app.platform.room.RoomSetupLauncher

import android.content.pm.PackageManager
import android.util.Log
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import dev.plumb.app.platform.voice.AndroidVoice
import dev.plumb.app.platform.voice.VoiceStatus
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.core.ecs.AnchorComponent
import com.pico.spatial.core.ecs.anchor.AnchorTarget
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat as SdkQuat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.panelSize
import com.pico.spatial.ui.foundation.content.setAccessibilityActions
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.ui.plumb.components.CONTROL_PANEL_HEIGHT
import dev.plumb.app.ui.plumb.components.CONTROL_PANEL_WIDTH
import dev.plumb.app.ui.plumb.components.ControlPanel
import dev.plumb.app.ui.plumb.components.DimensionLabel
import dev.plumb.app.ui.plumb.components.LABEL_HEIGHT
import dev.plumb.app.ui.plumb.components.LABEL_WIDTH
import dev.plumb.app.ui.plumb.components.PLAN_PANEL_HEIGHT
import dev.plumb.app.ui.plumb.components.PLAN_PANEL_WIDTH
import dev.plumb.app.ui.plumb.components.PlanPanel
import dev.plumb.app.ui.plumb.components.RECALL_CHIP_HEIGHT
import dev.plumb.app.ui.plumb.components.RECALL_CHIP_WIDTH
import dev.plumb.app.ui.plumb.components.RecallChip
import dev.plumb.app.ui.plumb.scene.RoomScene
import kotlinx.coroutines.isActive

private const val TAG = PlumbViewModel.TAG
private const val SPATIAL_DATA = "com.picovr.permission.SPATIAL_DATA"
private const val CONTROL_ID = "plumb-control-panel"
private const val PLAN_ID = "plumb-plan-panel"
private const val LABEL_ID = "plumb-dimension-label"
private const val CHIP_ID = "plumb-recall-chip"
private const val CHIP_SCALE = 1.0f

/** Stage-space window placement (floor origin, +Y up, user looking down -Z at launch). */
private val CONTROL_POSITION = Vector3(0.62f, 1.45f, -1.55f)
private const val CONTROL_YAW = -2f
private val PLAN_POSITION = Vector3(-0.66f, 1.45f, -1.6f)
private const val PLAN_YAW = 2f
private const val PANEL_SCALE = 1.25f
private const val LABEL_SCALE = 2.4f

/**
 * Puts the two windows in front of the user. They hang off a camera-anchored entity: in ONCE mode
 * it snaps to the head once and then stays put in the room (pinned); in CONTINUOUS mode it rides
 * along with the head (follow). Re-docking makes a fresh anchor, so "Bring panels here" works
 * without reading the head pose (camera-anchored poses are not readable from the scene graph).
 */
private class PanelRig(private val content: SpatialViewContent, private val control: Entity, private val plan: Entity, chip: Entity) {
    private var anchor: Entity? = null
    private val chipAnchor = Entity().apply { setName("Plumb_RecallChipAnchor") }
    private val chip = chip

    init {
        chipAnchor.components.set(AnchorComponent(AnchorTarget.createCameraTarget(), AnchorComponent.TrackingMode.CONTINUOUS))
        content.addEntity(chipAnchor)
        chip.setParent(chipAnchor)
        chip.place(PanelDock.chip, CHIP_SCALE)
    }

    fun dock(follow: Boolean) {
        val next = Entity().apply { setName("Plumb_PanelDock") }
        val mode = if (follow) AnchorComponent.TrackingMode.CONTINUOUS else AnchorComponent.TrackingMode.ONCE
        next.components.set(AnchorComponent(AnchorTarget.createCameraTarget(), mode))
        content.addEntity(next)
        control.setParent(next)
        plan.setParent(next)
        control.place(PanelDock.control, PANEL_SCALE)
        plan.place(PanelDock.plan, PANEL_SCALE)
        anchor?.let { if (it.valid) it.destroy() }
        anchor = next
        // While the panels follow, they are always in view and the chip is not needed.
        chip.enabled = !follow
    }
}

private fun Entity.place(pose: PanelPose, scale: Float) {
    components.get<TransformComponent>()?.apply {
        setPosition(Vector3(pose.position.x, pose.position.y, pose.position.z))
        setEulerAngles(EulerAngles(pitch = 0f, yaw = pose.yawDeg, roll = 0f))
        setScaleVector(Vector3(scale))
    }
}

/** Plumb Stage content: room overlay, placed units, install markers and three windows. */
@Composable
fun PlumbScreen(viewModel: PlumbViewModel = viewModel(factory = PlumbViewModel.Factory)) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var scene by remember { mutableStateOf<RoomScene?>(null) }
    var content by remember { mutableStateOf<SpatialViewContent?>(null) }
    var label by remember { mutableStateOf<Entity?>(null) }
    var rig by remember { mutableStateOf<PanelRig?>(null) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Log.i(TAG, "spatial data permission granted=$granted")
        viewModel.onEvent(PlumbEvent.PermissionResult(granted))
    }
    LaunchedEffect(Unit) {
        val granted = context.checkSelfPermission(SPATIAL_DATA) == PackageManager.PERMISSION_GRANTED
        if (granted) viewModel.onEvent(PlumbEvent.PermissionResult(true)) else permission.launch(SPATIAL_DATA)
    }

    DisposableEffect(Unit) {
        onDispose {
            scene?.close()
            scene = null
        }
    }

    // Debug builds: `adb shell am broadcast -a dev.plumb.app.debug.SAY --es text "..."` acts as speech.
    DisposableEffect(Unit) {
        val unregister = DebugSayReceiver.register(context) { viewModel.onEvent(PlumbEvent.Say(it)) }
        onDispose { unregister() }
    }

    // Assistant voice: optional. Replies are read aloud when a TTS engine exists.
    val voice = remember { AndroidVoice(context) }
    DisposableEffect(voice) { onDispose { voice.close() } }
    val voiceStatus by voice.status.collectAsStateWithLifecycle()
    val listen = { voice.listen { text -> viewModel.onEvent(PlumbEvent.Say(text)) } }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Log.i(TAG, "record audio permission granted=$granted")
        if (granted) listen() else voice.micDenied()
    }
    val onTalk = {
        when {
            voiceStatus == VoiceStatus.LISTENING -> voice.stopListening()
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> listen()
            else -> mic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val voiceNotice by voice.notice.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, voice) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) voice.pause() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // Keyed on the whole transcript so a reply identical to the previous one is still spoken.
    val transcript = uiState.assistant.transcript
    LaunchedEffect(transcript) {
        val lastLine = transcript.lastOrNull()
        if (lastLine != null && !lastLine.fromUser) voice.speak(lastLine.text)
    }

    LaunchedEffect(scene, uiState) {
        val s = scene ?: return@LaunchedEffect
        s.sync(uiState, content ?: return@LaunchedEffect)
        val tag = label ?: return@LaunchedEffect
        val pose = s.labelPose(uiState)
        tag.enabled = pose != null && uiState.mode == Mode.DESIGN
        if (pose != null) {
            val (p, q) = pose
            tag.components.get<TransformComponent>()?.apply {
                setPosition(Vector3(p.x, p.y, p.z))
                setQuaternion(SdkQuat(q.x, q.y, q.z, q.w))
                setScaleVector(Vector3(LABEL_SCALE))
            }
        }
    }

    LaunchedEffect(rig, uiState.panelRecall, uiState.panelsFollow) {
        rig?.dock(uiState.panelsFollow)
    }

    val occluders by viewModel.occluders.collectAsStateWithLifecycle()
    LaunchedEffect(scene, occluders) {
        scene?.syncOccluders(occluders)
    }

    LaunchedEffect(scene) {
        val s = scene ?: return@LaunchedEffect
        val start = withFrameNanos { it }
        while (isActive) withFrameNanos { now -> s.animate((now - start) / 1_000_000_000f) }
    }

    val controlSize = panelSize(CONTROL_PANEL_WIDTH, CONTROL_PANEL_HEIGHT)
    val planSize = panelSize(PLAN_PANEL_WIDTH, PLAN_PANEL_HEIGHT)
    val labelSize = panelSize(LABEL_WIDTH, LABEL_HEIGHT)
    val chipSize = panelSize(RECALL_CHIP_WIDTH, RECALL_CHIP_HEIGHT)

    SpatialView(
        modifier = Modifier.pointerInput(Unit) {
            detectSpatialTapGesture(context = context, targetedToEntity = TargetEntity.any { scene?.isTappable(it) == true }) { tap ->
                val s = scene ?: return@detectSpatialTapGesture
                val c = content ?: return@detectSpatialTapGesture
                val unitId = s.unitIdOf(tap.targetEntity)
                val wallId = s.wallIdOf(tap.targetEntity)
                when {
                    unitId != null -> viewModel.onEvent(PlumbEvent.SelectUnit(unitId))
                    wallId != null -> {
                        val local = c.convertPosition(
                            Vector3(tap.position.x, tap.position.y, tap.position.z),
                            ViewCoordinateSpace.Local,
                            c.localSpatialCoordinateSpace,
                        )
                        val t = s.tracking.convertPositionFrom(local, s.root)
                        val hit = Vec3(t.x, t.y, t.z)
                        val wall = uiState.room.surface(wallId)
                        Log.i(TAG, "3D tap wall=$wallId hit=$hit planeDist=${wall?.distance(hit)}")
                        viewModel.onEvent(PlumbEvent.TapWall(wallId, hit))
                    }
                }
            }
        },
        attachments = {
            AttachmentPanel(id = CONTROL_ID, size = controlSize) {
                PicoTheme {
                    ControlPanel(uiState, viewModel::onEvent, onRequestPermission = { permission.launch(SPATIAL_DATA) }, voice = voiceStatus, voiceNotice = voiceNotice, onTalk = onTalk,
                        onRoomSetup = { RoomSetupLauncher.open(context) },
                    )
                }
            }
            AttachmentPanel(id = PLAN_ID, size = planSize) { PicoTheme { PlanPanel(uiState) } }
            AttachmentPanel(id = LABEL_ID, size = labelSize) { PicoTheme { DimensionLabel(uiState) } }
            AttachmentPanel(id = CHIP_ID, size = chipSize) { PicoTheme { RecallChip(onClick = { viewModel.onEvent(PlumbEvent.BringPanels) }) } }
        },
    ) { viewContent, attachments ->
        content = viewContent
        val control = checkNotNull(attachments.entity(CONTROL_ID)) { "Control panel attachment missing" }
        control.components.get<TransformComponent>()?.apply {
            setPosition(CONTROL_POSITION)
            setEulerAngles(EulerAngles(pitch = 0f, yaw = CONTROL_YAW, roll = 0f))
            setScaleVector(Vector3(PANEL_SCALE))
        }
        control.components.set(AccessibilityComponent(label = "Plumb controls", value = "Scan, design and install tools"))
        viewContent.setAccessibilityActions(entity = control, semanticId = "plumb.control_panel") {}
        viewContent.addEntity(control)

        val plan = checkNotNull(attachments.entity(PLAN_ID)) { "Plan panel attachment missing" }
        plan.components.get<TransformComponent>()?.apply {
            setPosition(PLAN_POSITION)
            setEulerAngles(EulerAngles(pitch = 0f, yaw = PLAN_YAW, roll = 0f))
            setScaleVector(Vector3(PANEL_SCALE))
        }
        plan.components.set(AccessibilityComponent(label = "Floor plan and materials", value = "Live plan of the scanned room"))
        viewContent.setAccessibilityActions(entity = plan, semanticId = "plumb.plan_panel") {}
        viewContent.addEntity(plan)

        val created = RoomScene(onCloseRoom = { viewModel.onEvent(PlumbEvent.CloseRoom) })
        runCatching {
            viewContent.addEntity(created.root)
            created.build(
                trackingPosition = created.root.convertPositionFrom(Vector3(0f, 0f, 0f), null),
                trackingRotation = created.root.convertRotationFrom(SdkQuat.identity(), null),
            )
            val tag = checkNotNull(attachments.entity(LABEL_ID)) { "Label attachment missing" }
            tag.components.set(AccessibilityComponent(label = "Selected unit dimensions", value = "Distance from wall end and height"))
            viewContent.setAccessibilityActions(entity = tag, semanticId = "plumb.dimension_label") {}
            created.tracking.addChild(tag)
            tag.enabled = false
            label = tag
        }.onSuccess {
            scene = created
            val origin = created.tracking.convertPositionFrom(Vector3(0f, 0f, 0f), created.root)
            viewModel.onLaunchPoint(Vec3(origin.x, origin.y, origin.z))
            Log.i(TAG, "SCENE_READY launchPoint=(${origin.x}, ${origin.y}, ${origin.z})")
            runCatching {
                val chip = checkNotNull(attachments.entity(CHIP_ID)) { "Recall chip attachment missing" }
                chip.components.set(AccessibilityComponent(label = "Bring panels here", value = "Moves the Plumb panels in front of you"))
                viewContent.setAccessibilityActions(entity = chip, semanticId = "plumb.recall_chip") {}
                rig = PanelRig(viewContent, control, plan, chip)
            }.onFailure { Log.w(TAG, "panel docking unavailable; panels stay at their launch positions", it) }
        }.onFailure {
            Log.e(TAG, "Scene build failed", it)
            created.close()
        }
    }
}
