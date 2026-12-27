# How Plumb was built: agent log

Plumb was built in one overnight session (26–27 Dec 2026) by an AI coding agent working on
its own, driving the PICO toolchain end to end. A person set the goal ("a headset overlay
for installers: mark points and place things on real walls") and left. This log records
what the agent did, which tools it used, and which problems it found and fixed itself.
It's here for the "Agentic Work / Workflow" judging and to explain the AI usage the
submission rules ask for.

## Loop

Every feature went through the same loop, with no human in it:

1. **Probe** the platform when the answer wasn't in the docs (a throwaway app that logs
   what the SDK actually returns).
2. **Write the rule as SDK-free Kotlin plus a unit test** (geometry, layout, conflicts,
   install planning, reducer).
3. **Build and install** with Gradle and `pico-cli app install / launch`.
4. **Drive the app** on the PICO emulator with `pico-cli emulator input tap`, using the
   controller and eye-hand sources.
5. **Look**: `pico-cli capture screenshot`, then the agent reads the image itself and
   compares it with what it meant to build.
6. **Check** with the PICO app validator and the accessibility project/runtime audits.
7. Fix what the screenshot or check showed and loop again.

`tools/demo-flow.sh` is that loop made repeatable: it clears saved data, launches, taps
through Scan → Design → services → Install and saves numbered screenshots.

## Timeline (approximate)

| Step | What the agent did |
|---|---|
| Setup | Installed and checked the PICO CLI, SDK and emulator from the official setup guide (next to an existing Android Studio); verified with a solar-system smoke app |
| Research | Read the competition site, compared the idea with the judging criteria, wrote a strategy note |
| Probe | Built a probe app that logs every semantic plane in the emulator room (57 planes: walls, floor, ceiling, doors, windows, furniture), with sizes, positions and orientations |
| Core | Wall frames from planes, tap-to-wall hit conversion, cabinet catalog, snapping, flush placement, door/window conflicts, install planner (level lines, drill points, steps), two SpatialUI windows |
| Fixes from screenshots | Panels faced away from the user (yaw sign differs from the assumption), so changed to near-zero yaw. Placed units overlapped, so added auto-slide. Amber hazard crosses blended into the yellow cable, so switched to a red cross with an amber frame |
| Checks | Validator flagged a missing `domain/model` layer and fixed colors, so it split the models and moved to theme roles. The runtime a11y audit failed on a conditional component, so it switched to scenario audits (launch, unit selected) |
| Robustness | Found from logs that the room was re-emitted ~8× in 40 s because plane order varied; sorted surfaces and deduplicated (2 emits). A brief tracking drop could wipe the layout, so walls in use are now pinned. Tested the permission path from a fresh install (deny → retry → allow) |
| Features | Hidden pipes/cables with drill clearance (BIM-lite), collisions with real furniture and other walls, save/restore, auto-fill that works around services, sound cues |
| Video | Recorded a full raw walkthrough with `pico-cli capture record` |

## Problems the agent caught on its own

- **Emulator input timing**: eye-hand taps landed on the *previous* gaze target with a
  short pinch on panels; a 900 ms hold fixed that. On 3D walls the long pinch never fired
  (temporary logging showed the wall was targeted but no tap came), and a controlled test
  with short pinches at different points showed each landing on the previous point. It
  recorded eye-hand on walls as unverified and told judges to use the controller.
- **Real-geometry replay**: to test a wall with a window that taps couldn't reach, it
  turned the recorded emulator surfaces into a unit test. That exposed a false "runs into
  another wall" at the niche corner, where neighbouring planes overlap by ~2 cm. It gave
  wall checks their own 3 cm tolerance.
- **Auto-fill result looked wrong** (no base cabinets). The agent logged every detected
  surface, found the emulator's sideboard fills the space under that wall, and confirmed
  the result was right instead of "fixing" it.
- **README promise vs behaviour**: the testing steps would have traced a cable along the
  wall-cabinet fixing line and then asked for auto-fill, which would place nothing. The
  agent caught it by running the README steps on the emulator and made auto-fill move
  the wall row to clear the cable.
- **Mode switch left a tool armed**: after Install → Design, wall taps still traced
  pipes. Seen in a screenshot, fixed, regression test added.

## Numbers at the end of the night

- 33 unit tests, all passing, including a replay of the emulator room's real geometry.
- PICO app validator: all build checks pass.
- Accessibility: project audit 0 errors / 0 warnings; runtime audits 0 errors.
- No crash in any emulator run.

## What a person still has to do

Product name, account and portal registration, the GitHub repository, reading the
official rules, real-headset testing and the final video edit.

## Dec 27 — scanning and panel fixes

- **Wall in the middle of the room**: after tracking re-localised, every plane got a new id
  in a new frame. The reducer "pinned" walls that had items on them, so the old wall stayed
  at its old-frame position. Fix: no pinning; anchors resynced from the platform snapshot;
  items re-attached to the wall of the same size or parked until it returns. Regression test
  replays the real saved layout. Not reproduced live (the repro was lost on relaunch).
  Lost data: pipes S3–S7 and cabinets U31–U37 from that session were dropped by a relaunch
  of a diagnostic build before the fix; they survive only in the test fixture.
- **Curved walls**: environment mesh added. Walls are trimmed where the mesh bends away and
  the bend is drawn as a curved run (radii 0.5 m and 0.67 m on the emulator).
- **Shelf niches**: recess planes grouped into niches with their shelf boards (3 + 1).
- **Window wall**: window mesh / curtain-with-sill becomes a full-height glass wall.
- **Panels behind you**: panels now dock in front of you at launch, with a head-locked
  "Bring panels here" chip and a "Follow me" switch. Verified on the emulator by turning
  the camera 90° and pressing the chip (screenshots in `research/plumb/scan/`).

## Dec 27 — real-world occlusion

- Root cause: passthrough has no depth in SDK 6.3.4 and furniture meshes were discarded, so
  virtual content always drew in front. Fix: furniture triangles from the environment mesh
  rendered as invisible depth-writing occluders, drawn first via a shared `DrawOrderGroup`.
- Tried and rejected: opaque occluder (renders black); occluder ordered last (no effect).
  The draw-order rule is the reverse of the bundled guide; recorded in code and docs.
- Verified with same-pose emulator screenshots (`docs/occlusion/`). Real headset untested.
- Live confirmation of the re-localisation fix: switching the emulator scene away and back,
  the app reported "Wall found again under a new scan: moved 8 item(s) back onto it."
- Custom emulator background test: a 2:1 panorama set with `pico-cli emulator config set
  background <png>` displays as passthrough, but Plumb then sees 0 planes and 0 mesh anchors
  (`ROOM walls=0`, `mesh resync anchors=0`). Only the built-in presets come with room geometry.
  A custom panorama is a backdrop and cannot be used to test scanning.

## Dec 27 — what is inside the wall, and the assistant

- New: hand-marked fittings → guessed cable/pipe zones (DIN 18015-3 / BS 7671, sources in
  `docs/INFRASTRUCTURE.md`), user notes that remove guesses, drill warnings for holes in guessed
  zones, and a rule-based assistant with a guided wall survey (text, buttons, on-device voice).
- Emulator run (`research/plumb/infra/`): survey → socket + switch tapped on the back wall →
  7 cable zones drawn → "No cables in this wall" → 0 zones, green note.
- Bug found on the emulator: after the correction the cabinets kept the caution colour. Infra
  events refreshed the zones but not the install plan. Fixed (results go through `derive`) with a
  regression test that also covers the reverse case (a new fitting must flag existing holes).
- Emulator: no speech recognizer or TTS, so voice is untested. Eye-hand taps hit the view centre.
- Independent review (CHANGES REQUESTED) found: loose phrases ("nothing", "no power sockets on
  this wall", "no, there are pipes") cleared whole walls; no way to undo a note; guessed holes drawn
  like traced ones; BS 7671 missing in-line bands for switches, lights and the fuse box; notes moved
  to a same-size wall; voice in the system language; TTS could speak into the open mic. All fixed
  with tests (80): whole-wall notes need a yes, questions / bare "no" never count, "next wall" lets
  go of the wall, undo note, broken-tick marks for guessed holes, BS in-line bands, notes wait for
  their own wall, English voice, no speaking while listening, mic/recognition notices.

## Dec 27 — rooms with no scan data

- Problem: a real headset only reports walls the system room setup knows about; a custom emulator
  background gives 0 walls. Plumb waited forever.
- Research (sources in `docs/SCANNING.md`): no Spatial SDK API to request a scan; PICO's Room Capture
  is a system app; a real-device Kotlin project opens it with `pui.action.roomcapture`.
- Built: *Run room setup* (with a fallback notice), *Draw walls by hand* (floor-corner taps →
  ordinary planes, saved with the layout), assistant commands, tests (89).
- Emulator demo on a custom panorama (`research/plumb/manual-walls/`): 0 walls → 4 hand-drawn
  walls → 3 units → install guide; walls restored after reinstall. Bug found: the closing tap hit
  the first wall's collider; wall taps now count as floor taps while drawing.
- Emulator background restored to `bedroom_day`.

## Dec 27 — Claude command understanding

- No Claude speech API exists (checked platform.claude.com feature list). Built Claude as an
  interpreter in front of the rule-based assistant: unknown sentences → one strict tool call with an
  enum of the assistant's own commands → run through the assistant (confirmations kept).
- Anthropic Java SDK 3.24.0 on Android: compiles, and on the emulator with an invalid key it sent the
  request and handled the 401 (screenshot in `research/plumb/claude-commands/`). No real key yet.
- Debug-only `dev.plumb.app.debug.SAY` broadcast + `scripts/say.sh` to test without a microphone.
- Review fixes: destructive commands and yes/no removed from Claude's list; answers dropped when
  the selection/mode changed meanwhile; commands stop at a whole-wall question; key only in debug.
  The 401 test does not exercise the request body (auth runs first).
- 101 tests.

