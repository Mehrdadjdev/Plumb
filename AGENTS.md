# Plumb — project guidance

Room-aware cabinet/shelf planning and install guide. PICO Spatial SDK 6.3.4, package
`dev.plumb.app`, Mixed Stage (passthrough), SpatialUI in `PicoTheme` (no Material).
Built for the PICO Space Program, Track A (native Kotlin).

## Environment
- Always run tools through `../../spaceprogram-env.sh <cmd>` (JAVA_HOME=Temurin 21, ANDROID_HOME, PICO_HOME, GRADLE_USER_HOME, telemetry off).
- Device: AVD `SpaceProgram_Smoke` (PICO Emulator 6.3.x), serial `emulator-5554`.
- Plane tracking needs runtime permission `com.picovr.permission.SPATIAL_DATA` (declared in the manifest, requested at launch; denial shows a retry button).

## Architecture
- `domain/geom` Vec3/Quat math (SDK-free). `domain/room` raw planes → `Surface` frames (normal = zero-extent local axis, flipped toward the room) and `RoomModel` (walls, openings, floorY from the FLOOR plane).
- `domain/layout` `LayoutEngine`: grid/height snapping, flush-to-neighbour, overlap auto-slide, conflicts (door/window clearance, overlap, off-wall, furniture and other-wall intersection by sampling the surface against the unit's box, fixing hole near a traced service), unit poses. `AutoFill` fills a wall row by row (widest first) with units that pass every conflict check and the service clearance.
- `domain/install` `InstallPlanner`: level lines, drill points (flagged when within `SERVICE_CLEARANCE_M` = 10 cm of a traced pipe/cable), ordered steps.
- `domain/model` room models (`Room.kt`), hidden services (`Services.kt`: two-tap traced pipe/cable segments in wall coordinates), `SavedLayout` (line-based codec, versioned header).
- Sound: `ui/plumb/SoundCue.kt` picks a cue by diffing state before/after a user event (pure, tested); `platform/audio/ToneSoundPlayer` synthesizes the tones into static `AudioTrack`s (no assets) and fails silent.
- `data/layout` `PrefsLayoutRepository`: SharedPreferences `plumb_layout` / `layout_v1`. The ViewModel saves debounced on change and restores once on the first room with walls; units map only onto walls that are present. `RoomUpdated` keeps walls in use if a scan update briefly drops them.
- `data/catalog` `CatalogRepository` (local catalog, illustrative prices). `data/room` `RoomScanRepository` wraps `PlaneTrackingManager`.
- `ui/plumb` `PlumbScreen` / `PlumbViewModel` / `PlumbUiState` (immutable state, sealed `PlumbEvent`, pure `reduce`). `ui/plumb/components` SpatialUI panels (control, floor plan + BOM, dimension label). `ui/plumb/scene/RoomScene` owns all Entities; one shared unit-box mesh scaled per use.
- Coordinates: plane anchors are in tracking space; the scene parents everything under a `tracking` entity aligned with tracking origin. Tap hits convert view-local → tracking via `convertPosition` + `convertPositionFrom`.

## Verification
- `./gradlew testDebugUnitTest assembleDebug` (33 tests: geometry, layout, collisions, services, auto-fill, install planner, reducer, persistence, sound cues; `EmulatorRoomReplayTest` replays the real emulator room geometry).
- `tools/demo-flow.sh [out-dir]` clears the saved layout, then drives Scan → Design → services → Install on the emulator and saves screenshots (assumes permission already granted and the default head pose).
- Screen recording: `pico-cli capture record -d emulator-5554 -o <file>.mp4 -t <s>` (ADB screenrecord; captures the full scene).
- Debug surface dump: `SURF …` lines at Log.d in `PlumbViewModel` (debug level is filtered on the emulator image; switch to Log.i temporarily).
- `python3 -I <pico>/.claude/skills/spatial-design-to-app/scripts/validate_app.py --generation-mode new_project --no-design-colors --checks build .`
- Accessibility: `pico-cli accessibility project-audit --project .` and `runtime-audit --device emulator-5554 --package dev.plumb.app`.
- Tap automation: use `--source controller --hold-ms 100` (reliable for panels and walls). `--source eye_hand`: panel buttons work with `--hold-ms 900` (shorter pinches land on the previous gaze target). Wall taps with injected eye-hand are unverified: 900 ms pinches targeted the wall entity but never fired a tap; 300 ms pinches at successive points registered at the *previous* tap's point (or not at all). Use the controller for anything on walls.

## Recovery
- Performance budget: `docs/performance/app-budget.md` — restore and respect before adding 3D load.
- Competition notes: `../../research/COMPETITION-INSIGHTS.md`. Setup checkpoint: `../../SETUP-RESUME.md`.
