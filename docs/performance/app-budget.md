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

## Budget for follow-up increments
- Keep Entities < 400 and draw calls proportional; reuse the shared box mesh and materials.
- No per-frame Compose state writes; animation goes frame loop → ECS transforms.
- Room updates are deduplicated (surfaces sorted by id + `distinctUntilChanged`): 2 updates in 40 s on the emulator instead of ~8.
- Services add 2–3 entities each (core, keep-out band, pending dot); auto-fill adds at most ~10 units per wall. Still well under budget.
- Any imported model, texture or VFX: measure on device first and record results here.
