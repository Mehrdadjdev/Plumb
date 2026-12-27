# What is inside the wall: fittings, guessed zones and the assistant

Plumb can't see through walls. It guesses where cables and pipes are *likely* to run from the
fittings you can see (sockets, switches, lights, taps), using published installation-zone
rules. It shows the guesses on the wall, lets you correct them from what you know, and warns you
when a drill hole falls in a guessed zone.

**A guess is never a measurement.** Before drilling, always check the wall with a detector.

## Provenance: where each piece of information comes from

| Provenance | Meaning | How it looks |
|---|---|---|
| **Traced** | You traced a pipe or cable with two taps (*Trace water pipe* / *Trace power cable*). | Solid core line with a keep-out band; holes within 10 cm turn red (a conflict) |
| **Guessed** (from fittings) | Inferred from the fittings you marked, by the zone rules below. | Tinted band (amber = cable, blue = pipe) with corner brackets, never a solid line. Three tint strengths show how likely each zone is |
| **Note** (you said it's clear) | "No pipes in this wall", "Nothing here", or a two-tap clear area. | Green area. It removes guesses of that kind inside it but **never removes traced services** |
| Document | Reserved for imported house plans (not built yet). | — |

The safety rules:
- A guessed zone and a traced service never look alike.
- A hole in a guessed zone gets a dim amber frame and pulses. The step text says "guessed … zone
  (not measured). Check with a detector". The unit turns a softer caution colour, not the red used
  for measured conflicts.
- **The absence of a guess never means safe.** The wall summary says so ("No guesses on this
  wall. That does not mean it is empty."), and so does the default drill-step text.
- A note can only remove *guesses*. Traced pipes and cables stay.

## Zone rules (with sources)

Choose the rule set in Design → Fittings: **DIN 18015-3 (EU practice)** (default) or **BS 7671 (UK)**.

**DIN 18015-3** (Germany; widely used as EU practice), installation zones for concealed cables:
- horizontal zones 15–45 cm below the ceiling and 15–45 cm above the floor; middle zone 100–130 cm
  (used where sockets or switches sit at that height);
- vertical zones 10–30 cm beside doors, windows and wall corners;
- vertical runs from each fitting up (switches, lights) or up and down (sockets) to the nearest
  horizontal zone.
Sources: baunetzwissen.de "Installationszonen"; jung-group.com installation-zone guide; DIN 18015-3
(dinmedia.de).

**BS 7671** regulation 522.6.202 (UK), cables concealed in walls less than 50 mm deep without
protection must run:
- within 150 mm of the top of the wall or of a corner; or
- horizontally or vertically in line with an accessory (socket, switch).
Sources: IET *Wiring Matters* (electrical.theiet.org, 2015, "Cables concealed in walls");
tlc-direct / NICEIC "Cables concealed in walls".

**Pipes**: no zone standard exists. Plumb uses common practice: a strip straight below each sink,
toilet or radiator (and up to 2.2 m above a shower), plus a band near the floor. These carry lower
confidence than cable zones.

Code: `domain/infra/ZoneRules.kt` (bands), `InfraInference.kt` (zones from fittings, clipped to the
wall, minus openings and notes), `domain/install/InstallPlanner.kt` (suspect holes, 3 cm margin).

## The assistant

The assistant is rule-based and runs entirely on the device (`ui/plumb/Assistant.kt`). It
understands short commands such as "find pipes and cables", "this wall", "socket", "done",
"no pipes in this wall", "nothing behind here", "uk rules", "hide guesses", "add a wall cabinet",
"install mode", "undo" and "help". It also leads a guided survey for a room with no plans:

1. **Pick a wall**: "this wall" (or tap one).
2. **Show me the power fittings**: tap each socket, switch and light, then say "done".
3. **Show me the water fittings**: sinks, radiators, the toilet or shower, then "done".
4. **Review**: it says how many cable and pipe zones it guessed, then asks for corrections
   ("I've seen behind this wall, there's no pipe") before you move to the next wall.

Every suggestion button, the text box and the talk button send the same command, so the same flow
works by voice, by typing or by tapping.

### Voice and privacy

- Speech uses Android's on-device `SpeechRecognizer` and `TextToSpeech` when the headset provides
  them. Plumb sends nothing to its own servers and has no network code. Which recognizer runs
  (on-device or a system service) depends on the device's speech settings.
- The microphone is used only while you hold or press **Talk** (permission `RECORD_AUDIO`, asked
  the first time).
- The PICO Emulator has neither a recognizer nor a TTS engine (`voice: recognition=false tts=false`
  in the log). The card then shows "No voice" and the text box and buttons still work.
- No API keys are in the app or the repository.

## Limitations and what is unverified

- Guesses are general rules. Old buildings, DIY wiring, other countries and renovations break them.
- Fittings are marked by hand. The SDK has no switch, socket or light labels, and the camera isn't
  available to the app, so automatic detection would need an on-device SpatialML model (not built).
- Voice is unverified: the emulator has no speech services, and no headset was tested.
- Reading house documents (plans, PDFs) and placing them on the walls is not built yet.
- Real-device behaviour of the overlays (tint strength in passthrough, occlusion) is unverified.
