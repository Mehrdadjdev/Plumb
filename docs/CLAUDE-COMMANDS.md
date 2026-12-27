# Claude command understanding

The rule-based assistant only knows fixed phrases ("socket", "no pipes in this wall", "next step").
With Claude switched on, anything else the user says or types goes to Claude, which turns it into
those phrases; the assistant then runs them exactly as if the user had said them.

```
"could you put a 60 cupboard up there"           (typed, injected, or later: speech-to-text)
        │  rules don't understand → "One moment…"
        ▼
Claude (one request: system prompt + short app summary + one strict tool)
        │  run_commands {commands: ["design", "add wall cabinet 60"], reply: "Tap the wall where it goes."}
        ▼
Assistant runs each command → same events, same checks as typed commands
```

There is no Claude speech API: the Claude API takes text (and images/documents) and returns text.
Speech-to-text is a separate choice, not made yet; until then, type or inject sentences.

## Why this design

- **One place for the rules.** Claude can only send commands from a fixed list (an `enum` in a
  strict tool schema, checked again in the app). It can't do anything the panel buttons can't.
- **Safety stays.** A whole-wall "no cables" still waits for the user's own "yes": the app drops a
  "yes" from Claude unless Plumb has just asked. The system prompt also forbids calling a wall safe.
- **Fast path first.** Known phrases never leave the headset; only unknown ones go to Claude.
- **Stale answers are ignored.** If the user says something else while Claude is thinking, the late
  answer is dropped.

## Set it up (personal testing)

1. Get an Anthropic API key from the Claude Console (https://platform.claude.com).
2. Put it in `local.properties` (git-ignored), then build:
   ```
   anthropic.apiKey=sk-ant-...
   ```
   or build with `ANTHROPIC_API_KEY=sk-ant-... ./gradlew assembleDebug`.
3. Install and launch. The Assistant card header reads "Assistant · understands free speech
   (Claude)". Without a key the app is unchanged (rules only, no network).

**The key ends up inside the APK.** Fine for your own emulator or headset; anyone with the APK can
extract it, so a build for other people must call a small server of yours that holds the key.

Model: `claude-opus-5-6` (`BuildConfig.CLAUDE_MODEL`), effort `low` to keep the wait short,
server-side refusal fallbacks on (`fallbacks: default`). Claude Opus 5.6 requires the account's
30-day data retention (not available under zero data retention).

## Test it without a headset

On the emulator, from the project folder (debug builds only):

```
scripts/say.sh could you put a 60 cupboard up there
scripts/say.sh I opened this wall, there is no wiring in it
```

`say.sh` sends `adb shell am broadcast -a dev.plumb.app.debug.SAY -p dev.plumb.app --es text "…"`;
the app treats it as speech. Or type in the Assistant card's text box. Watch the card, or
`adb logcat -s Plumb` for `claude: "…" -> [commands]`.

## What is sent

Per unknown sentence: the sentence, the mode, wall/unit/fitting counts, the selected wall's size,
the survey step, whether Plumb is waiting for a yes, the catalog names and the last few assistant
lines. No images, room geometry, positions, location or account data.

## Verified so far

- Unit tests (`ClaudeCommandsTest`): every allowed command is one the assistant understands; the
  waiting line, reply and commands are applied; late answers are dropped; a whole-wall note from
  Claude still waits for the user's yes; unknown commands are dropped; errors are shown.
- On the emulator with a deliberately invalid key: the SDK sent the request and the API answered
  401 within a second; the card showed the error and nothing ran
  (`research/plumb/claude-commands/01-fake-key-401.png`). Without a key the app stays rules-only.
- Not yet run with a real key: answer quality and latency are untested.

## Code

`ui/plumb/ClaudeCommands.kt` (allowed commands, tool schema, system prompt, context, sanitising),
`Assistant.applyInterpretation`, `platform/ai/ClaudeInterpreter.kt` (Anthropic Java SDK),
`platform/ai/DebugSayReceiver.kt`, `scripts/say.sh`.
