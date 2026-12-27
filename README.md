# Plumb

**Plan, mark and install on your real walls.** A mixed-reality tool for cabinet fitters,
shelf installers and home renovators on PICO, built with the native PICO Spatial SDK (Kotlin).

Plumb reads the room the headset already understands (walls, floor, doors, windows and
furniture), lets you lay out cabinets and shelves directly on the real wall, checks the
layout against the room, and then turns it into an on-wall install guide: level lines,
drill points and numbered steps exactly where the work happens.

## What it does

| Mode | On the wall | In the windows |
|---|---|---|
| **Scan** | Every detected wall outlined; doors/windows highlighted as keep-clear. Rounded corners drawn as curved runs, built-in shelf niches with their boards, full-height window walls | Live top-down floor plan; room stats (curved runs, glass walls, niches, shelves) |
| **Design** | Tap a wall to place units. They snap to a 1 cm grid and standard heights, slide flush against neighbours, and turn red when they block a door/window, overlap, leave the wall or **run into real furniture** | Catalog, nudge/raise/delete, dimension label, bill of materials with totals |
| **Hidden services** | Trace a water pipe or power cable in the wall with two taps; a keep-out band shows the 10 cm drilling clearance | Any fixing hole inside the band is flagged in Design and Install |
| **Auto-fill** | One tap lays out base and wall cabinets on the selected wall, skipping openings, furniture and traced services. If a cable runs along the fixing line, the wall row moves up or down to clear it | Message says how many fit, the run length and any height change |
| **Install** | Green laser level lines, pulsing red drill marks (amber frame = too close to a pipe/cable), ghosted units | Numbered steps with "Mark step done" |

The layout is saved on the device and restored on the same walls at the next launch. If tracking
re-localises and a wall comes back under a new id, its items move to the matching wall (same size);
until then they wait, saved, instead of floating where the wall used to be.

Real furniture hides the virtual units behind it (mesh-based occlusion, see `docs/OCCLUSION.md`).

The two windows open in front of you. A small **Bring panels here** chip stays low in your view and
calls them back after you turn or walk away; **Follow me** keeps them in view all the time.

## Run it

Requirements: PICO Emulator 6.3+ (or a PICO headset with spatial data), Android SDK, JDK 21.

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.plumb.app/.platform.LaunchActivity
```

## Testing instructions (emulator)

1. Launch Plumb. The system asks **Allow "Plumb" to Access Spatial Data?** Choose **Allow**.
   (If you choose Don't allow, Plumb shows an "Allow spatial data" button to ask again.)
2. **Scan**: wall outlines appear on the room within a few seconds and the floor plan
   builds itself. Tap the large wall in front of you (the niche with the round wall art).
3. **Design**: pick *Wall cabinet 60* and tap the wall twice, side by side. The second
   cabinet slides flush against the first. Pick *Floating shelf 120* and tap to the right.
   Try *Base cabinet 60* in front of the sideboard: it turns red, "Runs into existing furniture".
4. **Hidden services**: tap *Trace power cable*, then tap two points on the wall across the
   top of the cabinets. The cabinets turn red: their fixing holes are on the cable.
5. **Install**: step through with *Mark step done*. Level lines and drill marks appear on
   the wall; holes near the cable carry an amber warning frame.
6. Back in **Design**, tap *Clear layout*, then *Auto-fill this wall*. On this wall the
   sideboard fills the floor space, so Plumb skips base cabinets. If the cable you traced
   runs near the standard fixing height, the wall row moves up or down (the message says
   by how much) so that every hole stays clear of it.
7. Close and relaunch: the layout comes back on the same wall.

Short sound cues confirm placements, warnings and finished steps.

**On the emulator, use controller input.** Panel buttons also work with eye-hand pinches,
but tapping walls with injected eye-hand input in the emulator is unverified.

## How it's built

- Native Kotlin, PICO Spatial SDK 6.3.4, SpatialUI in `PicoTheme` (no Material), Mixed Stage.
- Room understanding: `PlaneTrackingManager` semantic planes plus the `MeshTrackingManager`
  environment mesh (permission `com.picovr.permission.SPATIAL_DATA`). Planes give the flat walls;
  the mesh trims them at rounded corners, traces the curved runs, and turns window meshes (or a
  curtain with only a sill behind it) into glass walls. Recess planes are grouped into niches
  with their shelf boards. Anchors are reconciled with `loadAllAnchors()` so stale ones vanish.
- Taps: `detectSpatialTapGesture` on per-wall colliders, converted from view space to
  tracking space; hits land within the collider's 2 cm half-thickness of the real wall.
- Architecture: SDK-free domain (`geom`, `room`, `layout`, `install`, `model`) with
  unit tests; a pure reducer for all UI rules; one scene class that owns every Entity.
- Verification: 48 unit tests (including replays of the emulator room's real planes + mesh and of the re-localisation bug), the PICO app validator, accessibility project/runtime
  audits, and `tools/demo-flow.sh`, which drives the whole flow on the emulator with
  PICO CLI and saves screenshots.

Prices and fixing positions are illustrative; real installs follow the manufacturer's sheet
and a cable/pipe detector.
