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
| **No room data?** | *Run room setup* opens the headset's room capture. Or *Draw walls by hand*: tap the floor at each corner and the walls appear (2.5 m high), ready for units and the install guide | "N (N by hand)" in the room stats; hand-drawn walls are saved with the layout |
| **Design** | Tap a wall to place units. They snap to a 1 cm grid and standard heights, slide flush against neighbours, and turn red when they block a door/window, overlap, leave the wall or **run into real furniture** | Catalog, nudge/raise/delete, dimension label, bill of materials with totals |
| **Hidden services** | Trace a water pipe or power cable in the wall with two taps; a keep-out band shows the 10 cm drilling clearance | Any fixing hole inside the band is flagged in Design and Install |
| **What's in the wall** | Mark the sockets, switches, lights and taps you can see. Plumb guesses where cables (amber) and pipes (blue) probably run, from DIN 18015-3 or BS 7671 installation zones. Tell it what you know ("no pipes in this wall") and the guesses go; traced services stay | Fittings section with zone rules, a show/hide switch and a summary that never calls an empty wall safe |
| **Assistant** | Guided survey for a room with no plans: it asks you to pick a wall, show it the power and water fittings, then correct its guesses | Assistant card: reply, suggestion buttons, text box and Talk (on-device speech where the headset has it). Optional: Claude understands free speech and turns it into these commands (`docs/CLAUDE-COMMANDS.md`) |
| **Auto-fill** | One tap lays out base and wall cabinets on the selected wall, skipping openings, furniture and traced services. If a cable runs along the fixing line, the wall row moves up or down to clear it | Message says how many fit, the run length and any height change |
| **Install** | Green laser level lines, pulsing red drill marks (amber frame = too close to a traced pipe/cable; dim pulsing amber = inside a *guessed* zone), ghosted units | Numbered steps with "Mark step done" |

The layout is saved on the device and restored on the same walls at the next launch. If tracking
re-localises and a wall comes back under a new id, its items move to the matching wall (same size);
until then they wait, saved, instead of floating where the wall used to be.

Real furniture hides the virtual units behind it (mesh-based occlusion, see `docs/OCCLUSION.md`).

Guessed zones are guesses, not measurements: rules, sources, provenance and privacy are in
`docs/INFRASTRUCTURE.md`. Always check with a detector before drilling.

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
8. **Assistant**: in the Assistant card tap *Find pipes and cables*, then *This wall*. Tap a
   point on the wall (a socket), then *Switch* and tap another point; tap *Done* twice (no water
   fittings). The wall shows amber cable zones and the cabinets over them turn a caution colour.
   Tap *No cables in this wall*: the assistant asks you to confirm for the whole wall. Tap *Yes*:
   the guesses disappear, a green note covers the wall and the cabinets turn back to normal
   (*Undo note* brings the guesses back). The emulator has no speech services, so *Talk* shows "No voice".

9. **No room data** (custom background): `pico-cli emulator config set background <2:1 png>`, launch
   Plumb: 0 walls. Tap *Draw walls by hand*, look down and tap the floor at four corners, then tap
   the first corner again. Four walls appear; units and the install guide work on them. See
   `docs/SCANNING.md` (why a headset may have no walls, and what Plumb does about it).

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
- Infrastructure: SDK-free `domain/infra` (fittings, zone rules, inference) and a rule-based
  assistant reducer (`ui/plumb/Assistant.kt`); speech through Android `SpeechRecognizer` /
  `TextToSpeech` only, no network code.
- Verification: 82 unit tests (including replays of the emulator room's real planes + mesh and of the re-localisation bug), the PICO app validator, accessibility project/runtime
  audits, and `tools/demo-flow.sh`, which drives the whole flow on the emulator with
  PICO CLI and saves screenshots.

Prices and fixing positions are illustrative; real installs follow the manufacturer's sheet
and a cable/pipe detector.
