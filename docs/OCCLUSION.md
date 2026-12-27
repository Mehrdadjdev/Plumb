# Real-world occlusion

Real furniture now hides virtual cabinets, shelves, markers and overlays that are behind it.

| Before (same camera pose) | After |
|---|---|
| ![before](occlusion/before-same-pose.png) | ![after](occlusion/after-same-pose.png) |

Before, the virtual wall cabinet is painted over the real floor lamp. After, the lamp shade and arc
are in front of the cabinet, the bed edge cuts the base of the orange cabinet, and the vase twig
cuts its top edge.

## Root cause

- The camera view (passthrough) is composited behind the app's layer and carries no depth in the
  public PICO Spatial SDK 6.3.4 API. Without app-supplied geometry for real objects, every virtual
  pixel wins the depth test, so virtual content always appears in front.
- `PicoRoomScanRepository` already ran `MeshTrackingManager`, but kept only WALL / WINDOW / DOOR
  mesh chunks for room analysis. Furniture geometry never reached the renderer.

## What the SDK offers (verified against the 6.3.4 jars with `javap`)

| Capability | Status in 6.3.4 |
|---|---|
| Per-pixel environment depth / depth API for occlusion | Not present (no depth or occlusion class in `core`, `sense` or UI jars) |
| `MeshTrackingManager` → `MeshAnchor.vertices / indices / semantics` (per-vertex label) | Present; works on the emulator (55 anchors in the apartment scene) |
| Occlusion material (RealityKit-style) | Not present |
| `UnlitMaterial` / `PhysicallyBasedMaterial`: `setBlendingMode`, `setDepthWrite`, `setDepthTest`, `setOpacity` | Present |
| `DrawOrderGroupComponent(group, order)` | Present; orders semi-transparent entities in a shared group |

PICO's own reference table lists `MeshTrackingManager` as "Environment mesh for collision /
occlusion" (`spatial-design-to-app/app-reference/capabilities/world-anchors.md`). No public PICO
page describes a dedicated occlusion API for the Spatial SDK; searches of the PICO developer site
returned only Unity/Unreal topics. The `pico-dev-knowledge` MCP was unreachable during this work.

## Approach

Mesh-based occlusion: the standard technique when no depth API exists (Meta's scene-mesh
occlusion, visionOS `OcclusionMaterial` on reconstructed meshes).

1. **Pick the geometry** — `domain/room/Occluders.kt` keeps triangles whose three vertices are
   labelled furniture/objects (TABLE, SOFA, CHAIR, CABINET, BED, PLANT, SCREEN, LAMP, …).
   Walls, floor, ceiling, doors and windows are excluded: the room overlay and install markers sit
   on them, and mesh noise (±1–2 cm) would cut holes in those overlays.
2. **Stream it** — `PicoRoomScanRepository.occluders` emits one compacted mesh per anchor, updated
   from anchor events and the 15 s / post-burst `loadAllAnchors()` resync; `PlumbViewModel`
   debounces it 700 ms. Rendering data only: not part of the reducer state or saved layout.
3. **Render invisibly, write depth** — `RoomScene.syncOccluders` keeps one entity per anchor under
   the tracking-space node (anchor pose + `MeshResource`), rebuilding only anchors whose mesh
   changed. Material: `UnlitMaterial`, `TRANSPARENT`, opacity 0, depth write + depth test on.
4. **Draw them first** — occluders and all virtual content share one `DrawOrderGroup`;
   occluders have order 1, content order 100. Virtual materials moved to the transparent pass at
   opacity 1 (they look the same) so that the group ordering applies to them.

No virtual object is moved and no render order is faked per object: hiding is decided per pixel
by the depth test against the real geometry.

## Alternatives tested on the emulator

| Trial | Result |
|---|---|
| A. `OPAQUE` occluder, colour alpha 0 | Depth works, but opaque writes alpha 1: furniture shows **black** ([screenshot](occlusion/rejected-opaque-occluder.png)) |
| B. Transparent occluder, order 100 vs content 1 (as the bundled guide's rule suggests) | Camera view visible, **no occlusion** |
| C. Same as B with opacity 0.01 | No occlusion (rules out zero-alpha culling) |
| D. Transparent occluder, order 1 vs content 100 | **Occlusion correct**, camera view visible — adopted |
| D with opacity 0 | Same as D — adopted (fully invisible) |

Measured rule: inside a draw-order group, the **smaller** order draws first. The bundled
`materials-lighting-effects.md` states the opposite; the code comment records the measurement.

## Testing

- Unit tests: `OccludersTest` (furniture triangles kept, structural surfaces never occlude,
  compaction). 52 tests in total pass.
- Emulator (PICO OS 6 emulator, `bedroom_day` apartment): mesh resync reports 55 anchors,
  28 with furniture, ~44k occluder triangles. Same-pose before/after screenshots above; a debug
  build with magenta occluders confirmed the mesh lines up with bed, lamp, plant and shelving.
- Regression: Scan, Design and Install render as before (Install screenshot: laser line, drill
  marks, ghosts); taps still hit wall colliders (occluders have no collider); A11Y project audit
  0 errors; PICO validator passes.

## Limitations

- **Static geometry only.** The mesh describes the room as scanned; people, pets and hands do not
  occlude (no depth API in 6.3.4). A moved chair occludes from its old place until the mesh updates.
- **Edge accuracy** is the mesh resolution (a few cm); thin parts (lamp arcs, plant twigs) are
  approximate and edges are hard, not feathered.
- **Real device untested.** Mesh density, update rate and semantic labels on a PICO headset may
  differ from the emulator. The headset must have scanned the room (look around; the system room
  setup) before furniture exists in the mesh.
- **Walls do not occlude.** A cabinet behind a wall in another room would show through it.
  Excluded on purpose (overlays live on walls); revisit with a small inward offset if needed.
- **Cost.** ~44k triangles in ~28 draws, depth-only (no colour). Virtual content now renders in the
  transparent pass, losing early-Z for those few meshes. Measure on device with
  `pico-app-performance-check` before release.

## Configuration

No new permission: mesh tracking uses the existing `com.picovr.permission.SPATIAL_DATA` runtime
permission and requires a Stage (Full Space). To check alignment, set `OCCLUDER_BLENDING` to
`TRANSPARENT` with a visible colour and alpha in `RoomScene.kt`.
