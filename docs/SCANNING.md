# Room data on a real headset vs the emulator

## The problem

| Where | What Plumb gets |
|---|---|
| Emulator, built-in room | The whole room in one go: planes and mesh for every wall, door, window and piece of furniture |
| Emulator, custom 2:1 background | Nothing: 0 planes, 0 mesh. The image is a backdrop with no depth |
| Real headset | Whatever the headset knows about the room. If the room was never set up on the headset, or was set up badly, there may be few or no walls |

Plumb used to wait forever ("Looking for walls… look around slowly."), so a room with no data
was a dead end. With 0 walls it now says "No walls yet. Run the headset's room setup, or draw the
walls by hand."

## What we know (and what we don't)

- **Verified (SDK 6.3.4 classes, javap):** `PlaneTrackingManager` and `MeshTrackingManager` offer
  only `start`, `stop`, `getState`, `loadAllAnchors`, `subscribeAnchorUpdate` and `anchorUpdates`.
  No Spatial SDK API asks for a scan or opens room capture. `WorldTrackingManager` can create,
  load and remove persistent anchors.
- **PICO documentation (Unity):** the scene (walls, floor, furniture) comes from the system
  "Room Capture" app, the headset's space calibration. Apps read its results but cannot create
  them: https://developer.picoxr.com/document/unity/space-calibration/?v=2.5.0
- **A real-device Kotlin Spatial SDK project** (spatial-paperplane, SDK 6.2.8) says it found no
  public binding to read the system scene-capture archive. It uses `MeshTrackingManager`, asks the
  user to scan the room and furniture in the system flow first, and opens that flow with
  the intent action `pui.action.roomcapture`, package `com.pvr.roomcapture`:
  https://github.com/Kristwy-Wei/spatial-paperplane (branch codex/room-challenges,
  `platform/RoomCalibrationLauncher.kt`).
- Since SDK 6.2.8, plane and mesh tracking need the runtime permission
  `com.picovr.permission.SPATIAL_DATA` (Plumb already asks for it).
- PICO 4 Ultra lists Spatial Mesh, Scene Capture and Spatial Anchors:
  https://developer.picoxr.com/blog/pico4-ultra-mr-features/
- **Unknown until we test on a headset:** whether planes come only from a room setup done
  beforehand or also grow while the app runs; how accurate the launch floor height is; how often
  anchors update. Earlier notes said the headset "builds the room as you look around". That was a
  guess, not a fact.

## The fix: three ways to get walls

1. **Headset room setup.** On the Scan panel, *Run room setup* opens the headset's room capture
   (`pui.action.roomcapture` in `com.pvr.roomcapture`). After the user scans and comes back, the
   walls load by themselves through the normal anchor updates. If nothing handles the intent (the
   emulator, or an OS build without it), the panel says to open room setup from the headset's
   settings instead.
2. **Live updates.** Plumb already rebuilds the room on every anchor change (debounced), so walls
   that arrive late or a few at a time just appear. A unit test feeds the real emulator room in
   four steps and checks that a cabinet placed on an early wall stays on it.
3. **Draw walls by hand** (works with no room data at all, including a custom background).
   *Draw walls by hand* puts an invisible floor at the launch floor height. Tap the floor at each
   corner where a wall meets it, then tap the first corner again (or *Close room*). Each pair of
   corners becomes a wall 2.5 m high. The walls go into `RoomBuilder` as ordinary planes, so
   Design, Auto-fill, guesses and the Install guide work unchanged. A floor is added under them
   when the scan has none. The walls are saved with the layout and come back before any scan, so
   the cabinets on them restore. *Undo wall* and *Remove hand-drawn walls* are there; the
   assistant understands "draw walls", "close the room", "undo wall" and "clear drawn walls".
   Hand-drawn walls are labelled "by hand" in the panel: they are measured by taps, not scanned.

   **Floor height.** Corners go on the scanned floor when there is one. Without one, Plumb uses the
   launch point (Stage origin), which is *not* always the floor: on the emulator it is at y = 0
   while the scanned floor of the built-in room is at y = 0.40. So the panel has *Floor down 5 cm* /
   *Floor up 5 cm* to line the floor tint up with the real floor; they move the hand-drawn walls too.
   Drill and cabinet heights are measured from this floor, so check it before drilling.

   **Limit.** Hand-drawn walls are saved in tracking coordinates. If the headset re-centres between
   sessions they come back in the wrong place. The panel says so and offers *Remove hand-drawn
   walls*; anchoring them to a `WorldTrackingManager` anchor is the next step.

Code: `domain/room/ManualWalls.kt`, `ui/plumb/ManualWallReducer.kt`,
`platform/room/RoomSetupLauncher.kt`, the floor pad in `RoomScene.rebuildFloorPad`, and
`RoomSourceSection` in `ControlPanel.kt`. Tests: `ManualWallsTest`.

## Emulator demo with a custom background (Dec 27)

Screenshots in `research/plumb/manual-walls/`. The background is
`custom-background-pano.png`, made with `make_pano.py`.

1. `01-empty.png`: custom background, 0 walls (taken before the 0-wall message was reworded). The panel offers *Run room setup* and
   *Draw walls by hand*. *Run room setup* logged "no handler" (the emulator has no room capture).
2. `03-drawing.png`: drawing. The corner post marks the last corner; the blue outline is the new wall.
3. `04-room-closed.png`: 4 walls, about 3.0 m × 3.6 m, closed by tapping the first corner
   again. Panel shows "4 (4 by hand)", the floor plan shows the room.
4. `05-design.png` / `07-units.png`: two wall cabinets and a base cabinet on the hand-drawn wall,
   bill of materials updated.
5. `08-install.png`: the install guide (9 steps, level line, drill marks) on the same wall.
6. Restart: the hand-drawn walls came back after reinstalling the app.
7. `09-restored-mixed.png` (built-in room): one hand-drawn wall plus a cabinet on a scanned wall;
   after a relaunch both came back ("14 (1 by hand)").

Bug found by review: a saved layout with hand-drawn walls was put back at startup and then counted
as "new work", which could cancel the pending restore of the cabinets. Only placed work counts now
(test + the relaunch above).

Bug found in the demo: the closing tap landed on the first wall's collider (the corner is at the
wall's base), not the floor, so it did nothing. While drawing, a tap on a wall now counts as a
floor tap (regression test).

With the custom background there is no floor, so the drawing floor was the launch point (y = 0),
with the camera about 1.65 m above it. A panorama has no depth, so the drawn walls do not line up
with the painted walls; on a headset the user taps the real corners.

Not shown on the emulator: *Run room setup* opening anything (no handler, it showed the fallback
notice), walls loading after room setup, voice. Auto-fill and guessed zones on hand-drawn walls are
covered by unit tests only.

## Still to check on a headset

- Does *Run room setup* open room capture, and do walls appear when the user comes back?
- Is the launch floor height right? (Hand-drawn walls use it when the headset gives no floor.)
- Do walls appear while the app runs, or only after a room setup?
- Mesh resync currently reloads all anchors on every update tick (about 14 times a minute on the
  emulator); check the cost on a headset.

## Next steps (not built)

- Drag a wall's top edge to set its height; mark doors and windows on hand-drawn walls.
- Mix both sources: draw only the walls the headset missed (it already works, but the panel
  could point at the open sides of the room).
