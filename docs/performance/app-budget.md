# App performance budget — Plumb

Status: emulator only; no real-device FPS measured yet (run `pico-app-performance-check` on hardware before submission).

## Current load (code-owned scene, emulator apartment: 17 walls, 2 openings)
- Entities: ~7 per wall (frame, tint, selected tint, 4 edges) ≈ 120, ~6 per opening, ~6 per placed unit, ~3 per install marker. Typical session 150–250.
- Meshes: one shared unit box (plus nothing imported). No textures, no models.
- Materials: ~14 unlit/PBR materials created once and shared. No dynamic lights added by the app.
- Physics: one box collider per wall and per unit (interaction only, no dynamics).
- Per-frame work: scale writes on the active install markers only (≤ ~10 entities).
- Scene rebuilds happen on state change; room updates are debounced 400 ms.
- 2D: control panel 600×760 dp and plan panel 520×760 dp at scale 1.25, dimension label 300×96 dp.

## Scan refinement load (added Dec 27)
- Mesh tracking (`MeshTrackingManager`) runs next to plane tracking. Only WALL / WINDOW / DOOR mesh
  chunks are kept (majority semantic); on the emulator apartment that is a few hundred KB of vertices.
- Room rebuild (`RoomBuilder`: facets, trims, curves, glass walls, niches) runs on `Dispatchers.Default`
  after the 400 ms debounce, never on the frame loop. Unit-test replay of the full apartment: well under 1 s on a laptop.
- Anchor resync with `loadAllAnchors()` after each update burst (1.2 s debounce) and every 15 s.
- Extra entities: per niche side / shelf ~3, per curve one strip mesh + 2 edges per segment (≈ 20).
  Emulator apartment after the change: 13 walls, 4 openings, 2 curves, 2 niches, 4 shelves.
- Per-room-rebuild resources (wall colliders, curve meshes) are released on each rebuild.
- Panels: two camera-anchor entities (panel dock, recall chip) and one 320×96 dp chip panel. No per-frame work.

## Occlusion load (added Dec 27)
- Occluders: one entity + mesh per environment-mesh anchor with furniture (emulator apartment: 28 anchors, ~44k triangles), depth-only (opacity 0). Rebuilt per anchor only when its mesh changes; updates debounced 700 ms.
- All virtual materials render in the transparent pass (opacity 1, depth write) so draw-order groups apply: no early-Z for those meshes (units, markers, overlays; ~200 entities).
- Device measurement still required (`pico-app-performance-check`).

## Infrastructure load (added Dec 27)
- Guessed zones: per zone a parent, one fill quad and 8 bracket bars (10 entities); typical wall 5–10 zones ≈ 100 entities. Fixtures 2–3 each, notes 10 each. Drawn only in Design/Install, rebuilt on state change (markers key), no per-frame work except the existing marker pulse.
- Six extra shared unlit materials (3 tint tiers × 2 kinds, edges) and one caution PBR.
- Voice: SpeechRecognizer/TTS only while talking or speaking; nothing when unavailable.
- If many walls are surveyed (> ~20 zones visible), hide guesses on unselected walls first.

## Budget for follow-up increments
- Keep Entities < 400 and draw calls proportional; reuse the shared box mesh and materials.
- No per-frame Compose state writes; animation goes frame loop → ECS transforms.
- Room updates are deduplicated (surfaces sorted by id + `distinctUntilChanged`): 2 updates in 40 s on the emulator instead of ~8.
- Services add 2–3 entities each (core, keep-out band, pending dot); auto-fill adds at most ~10 units per wall. Still well under budget.
- Any imported model, texture or VFX: measure on device first and record results here.
