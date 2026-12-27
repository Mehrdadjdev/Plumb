package dev.plumb.app.ui.plumb

import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.infra.ZoneRules
import dev.plumb.app.domain.install.InstallPlanner
import dev.plumb.app.domain.model.ServiceKind

/** Where the guided "find what's in my walls" survey is. */
enum class SurveyStep { OFF, PICK_WALL, SHOW_POWER, SHOW_WATER, REVIEW }

/** One line of the conversation. */
data class AssistantLine(val fromUser: Boolean, val text: String)

/**
 * The assistant's part of the screen state. [suggestions] are tappable replies: the same input
 * path as speech, so the whole loop works (and is testable) without a microphone.
 */
data class AssistantState(
    val step: SurveyStep = SurveyStep.OFF,
    val transcript: List<AssistantLine> = emptyList(),
    val suggestions: List<String> = Assistant.IDLE_SUGGESTIONS,
    /** Walls finished in this survey. */
    val surveyedWalls: Set<String> = emptySet(),
    /** A whole-wall "no pipes" waiting for a yes: it removes guesses, so it is never applied on a loose match. */
    val pendingWallClear: PendingWallClear? = null,
    /** Claude is available to interpret what the rules don't understand. */
    val smart: Boolean = false,
    /** What the user said that is with Claude right now; its answer is applied only if this still matches. */
    val thinkingAbout: String? = null,
    /** [ClaudeCommands.situation] when the question went to Claude. */
    val thinkingIn: String? = null,
) {
    val lastReply: String? get() = transcript.lastOrNull { !it.fromUser }?.text
}

/** A whole-wall clear claim the user still has to confirm; [resume] are the suggestions to restore. */
data class PendingWallClear(val wallId: String, val kinds: Set<ServiceKind>, val resume: List<String>)

/**
 * Rule-based assistant: understands short commands, drives the app through [PlumbEvent]s and
 * runs the survey dialogue. No network: every phrase it knows is in this file, so it behaves the
 * same on the emulator and on the headset. A speech recogniser or a language model can sit in
 * front of it later and hand it the same text.
 */
object Assistant {
    const val MAX_LINES = 12
    val IDLE_SUGGESTIONS = listOf("Find pipes and cables", "What's in this wall?", "Help")
    private val POWER_SUGGESTIONS = listOf("Socket", "Switch", "Wall light", "Fuse box", "Done")
    private val WATER_SUGGESTIONS = listOf("Sink or tap", "Radiator", "Toilet", "Shower", "Done")
    private val REVIEW_SUGGESTIONS = listOf("No pipes in this wall", "No cables in this wall", "Mark a clear area", "Next wall", "Finish")
    private val AFTER_NOTE_SUGGESTIONS = listOf("Undo note", "Next wall", "Finish")

    /** The user said (or tapped) [text]. Applies what it asks for and adds the reply. */
    fun hear(state: PlumbUiState, text: String, reduce: (PlumbUiState, PlumbEvent) -> PlumbUiState): PlumbUiState {
        // A new utterance supersedes one still with Claude.
        val heard = state.copy(assistant = state.assistant.copy(thinkingAbout = null, thinkingIn = null)).withLine(AssistantLine(true, text.trim()))
        return respond(heard, text, reduce, allowModel = true)
    }

    /**
     * Applies Claude's reading of [heard]: its reply, then each command as if the user had said it
     * (without echoing it), so confirmations and refusals work exactly as for typed commands.
     */
    fun applyInterpretation(
        state: PlumbUiState,
        heard: String,
        result: Interpretation,
        reduce: (PlumbUiState, PlumbEvent) -> PlumbUiState,
    ): PlumbUiState {
        if (state.assistant.thinkingAbout != heard) return state // stale: the user has said something else since
        val waiting = state.assistant.transcript.lastOrNull()?.takeIf { !it.fromUser && it.text == THINKING }
        val base = state.copy(
            assistant = state.assistant.copy(
                thinkingAbout = null,
                thinkingIn = null,
                transcript = if (waiting != null) state.assistant.transcript.dropLast(1) else state.assistant.transcript,
            ),
        )
        // The user tapped another wall or unit, or changed mode, while Claude was thinking: its
        // commands ("delete this", "no cables in this wall") would land on the wrong thing.
        if (state.assistant.thinkingIn != ClaudeCommands.situation(state)) {
            return base.reply("You moved on while I was thinking, so I didn't do that. Say it again if you still want it.")
        }
        if (result.error != null) {
            return base.reply("I couldn't ask Claude (${result.error}). Try a short command such as \"socket\" or \"help\".")
        }
        val commands = ClaudeCommands.sanitise(base, result.commands)
        var s = result.reply?.takeIf { it.isNotBlank() }?.let { base.reply(it.trim()) } ?: base
        for (c in commands) {
            s = respond(s, c, reduce, allowModel = false)
            if (s.assistant.pendingWallClear != null) break // the user answers this before anything else runs
        }
        if (commands.isEmpty() && result.reply.isNullOrBlank()) s = s.reply(FALLBACK)
        return s
    }

    private fun respond(heard: PlumbUiState, text: String, reduce: (PlumbUiState, PlumbEvent) -> PlumbUiState, allowModel: Boolean): PlumbUiState {
        val t = normalise(text)
        if (t.isEmpty()) return heard
        heard.assistant.pendingWallClear?.let { p ->
            val open = heard.copy(assistant = heard.assistant.copy(pendingWallClear = null, suggestions = p.resume))
            return when {
                t.matches(YES) -> confirmWallClear(open, p, reduce)
                t.matches(NO) -> open.reply("Okay, nothing changed. The guesses stay.")
                else -> understand(open, text, t, reduce, allowModel)
            }
        }
        return understand(heard, text, t, reduce, allowModel)
    }

    private fun understand(s: PlumbUiState, raw: String, t: String, reduce: (PlumbUiState, PlumbEvent) -> PlumbUiState, allowModel: Boolean): PlumbUiState {
        survey(s, t, reduce)?.let { return it }
        command(s, raw, t, reduce)?.let { return it }
        if (allowModel && s.assistant.smart) {
            return s.reply(THINKING).let {
                it.copy(assistant = it.assistant.copy(thinkingAbout = raw.trim(), thinkingIn = ClaudeCommands.situation(it)))
            }
        }
        return s.reply(FALLBACK)
    }

    private fun askWallClear(s: PlumbUiState, kinds: Set<ServiceKind>): PlumbUiState {
        val wall = s.selectedWall ?: return s.reply("Tap the wall you mean first, then tell me again.")
        val n = s.zones.count { it.wallId == wall.id && it.kind in kinds }
        return s.copy(assistant = s.assistant.copy(pendingWallClear = PendingWallClear(wall.id, kinds, s.assistant.suggestions), suggestions = listOf("Yes", "No")))
            .reply(
                "Mark the whole ${InstallPlanner.cm(wall.width)} cm wall as having no ${kindsText(kinds)}? " +
                    "That removes $n guessed zone(s) on it; traced ones stay. Say \"yes\" or \"no\".",
            )
    }

    private fun confirmWallClear(s: PlumbUiState, p: PendingWallClear, reduce: (PlumbUiState, PlumbEvent) -> PlumbUiState): PlumbUiState {
        if (s.room.surface(p.wallId) == null) return s.reply("That wall isn't detected any more, so I didn't change anything.")
        val next = reduce(s, PlumbEvent.DeclareWallClear(p.kinds, p.wallId))
        val after = if (next.assistant.step == SurveyStep.REVIEW) next.survey(SurveyStep.REVIEW, AFTER_NOTE_SUGGESTIONS) else next
        return after.reply(next.message)
    }

    /**
     * Lets the survey react to things done by pointing rather than talking: picking a wall moves
     * on to the fittings, marking a fitting is acknowledged. Called after every non-speech event.
     */
    fun observe(before: PlumbUiState, input: PlumbUiState): PlumbUiState {
        // A whole-wall question only stands while the user stays on that wall and mode.
        val after = input.assistant.pendingWallClear
            ?.takeIf { input.selectedWallId != before.selectedWallId || input.mode != before.mode }
            ?.let { p -> input.copy(assistant = input.assistant.copy(pendingWallClear = null, suggestions = p.resume)) }
            ?: input
        val a = after.assistant
        return when (a.step) {
            SurveyStep.PICK_WALL ->
                if (after.selectedWall != null && after.selectedWallId != before.selectedWallId) startPower(after) else after
            SurveyStep.SHOW_POWER, SurveyStep.SHOW_WATER -> {
                val added = after.fixtures.size > before.fixtures.size
                if (!added) after
                else {
                    val f = after.fixtures.last()
                    after.reply("Got the ${f.kind.label.lowercase()} at ${InstallPlanner.cm(f.point.height)} cm. Another one, or say \"done\".")
                }
            }
            else -> after
        }
    }

    // --- survey -------------------------------------------------------------------------------

    private fun survey(s: PlumbUiState, t: String, reduce: (PlumbUiState, PlumbEvent) -> PlumbUiState): PlumbUiState? {
        if (t.matches(START)) return startSurvey(s)
        if (s.assistant.step == SurveyStep.OFF) return null
        if (t.matches(STOP)) return s.withoutTools().survey(SurveyStep.OFF, IDLE_SUGGESTIONS).reply("Survey stopped. Your fittings and notes are kept.")
        return when (s.assistant.step) {
            SurveyStep.PICK_WALL -> when {
                t.matches(AT_WALL) && s.selectedWall != null -> startPower(s)
                t.matches(AT_WALL) -> s.reply("Tap the wall in front of you so I know which one you mean.")
                else -> null
            }
            SurveyStep.SHOW_POWER -> when {
                t.matches(DONE) || noFittings(t) -> startWater(s.withoutTools())
                else -> null
            }
            SurveyStep.SHOW_WATER -> when {
                t.matches(DONE) || noFittings(t) -> review(reduce(s.withoutTools(), PlumbEvent.ShowGuesses(true)))
                else -> null
            }
            SurveyStep.REVIEW -> when {
                t.matches(KEEP) -> s.reply("Okay, I'll keep the guesses as they are. Say \"next wall\" or \"finish\".")
                t.matches(NEXT_WALL) -> {
                    val done = s.assistant.surveyedWalls + listOfNotNull(s.selectedWallId)
                    // Let go of the finished wall, so nothing said next can land on it by mistake.
                    s.copy(selectedWallId = null, assistant = s.assistant.copy(surveyedWalls = done)).survey(SurveyStep.PICK_WALL, listOf("Finish"))
                        .reply("Walk to the next wall and tap it.")
                }
                t.matches(FINISH) -> finish(s)
                else -> null
            }
            SurveyStep.OFF -> null
        }
    }

    private fun startSurvey(s: PlumbUiState): PlumbUiState {
        val st = s.withoutTools().copy(mode = Mode.DESIGN)
            .copy(assistant = s.assistant.copy(surveyedWalls = emptySet()))
            .survey(SurveyStep.PICK_WALL, listOfNotNull("This wall".takeIf { s.selectedWall != null }, "Stop"))
        val current = if (s.selectedWall != null) " Or say \"this wall\" to start with the highlighted one." else ""
        return st.reply(
            "Let's work out what's inside your walls without a plan. Walk to a wall you want to drill into and tap it.$current " +
                "I'll ask you to show me the sockets, switches and taps on it.",
        )
    }

    private fun startPower(s: PlumbUiState): PlumbUiState {
        val wall = s.selectedWall ?: return s
        return s.withoutTools().copy(fixtureTool = FixtureKind.SOCKET, mode = Mode.DESIGN)
            .survey(SurveyStep.SHOW_POWER, POWER_SUGGESTIONS)
            .reply(
                "This wall is ${InstallPlanner.cm(wall.width)} cm wide. Show me every socket and switch on it: pick the kind, then tap each one. " +
                    "Say \"done\" when there are no more (or if there are none).",
            )
    }

    private fun startWater(s: PlumbUiState): PlumbUiState =
        s.copy(fixtureTool = FixtureKind.SINK).survey(SurveyStep.SHOW_WATER, WATER_SUGGESTIONS)
            .reply("Now water: is there a sink, tap, radiator, toilet or shower on this wall? Pick it and tap it, or say \"done\".")

    private fun review(s: PlumbUiState): PlumbUiState {
        val summary = zoneSummary(s.zones, s.selectedWallId)
        return s.survey(SurveyStep.REVIEW, REVIEW_SUGGESTIONS).reply(
            "$summary The amber bands are likely cable routes, blue bands likely pipes. They are guesses from the fittings, not measurements. " +
                "If you know something, tell me, for example \"no pipes in this wall\". Otherwise say \"next wall\" or \"finish\".",
        )
    }

    private fun finish(s: PlumbUiState): PlumbUiState {
        val walls = (s.assistant.surveyedWalls + listOfNotNull(s.selectedWallId)).size
        return s.withoutTools().survey(SurveyStep.OFF, IDLE_SUGGESTIONS).reply(
            "Survey done: $walls wall(s), ${s.fixtures.size} fitting(s), ${s.zones.size} guessed zone(s), ${s.claims.size} note(s). " +
                "Drill steps will warn you near any of them. Always check with a detector before drilling.",
        )
    }

    // --- commands -----------------------------------------------------------------------------

    private fun command(s: PlumbUiState, raw: String, t: String, reduce: (PlumbUiState, PlumbEvent) -> PlumbUiState): PlumbUiState? {
        fun run(vararg events: PlumbEvent): PlumbUiState = events.fold(s) { acc, e -> reduce(acc, e) }
        fun runAndSay(vararg events: PlumbEvent): PlumbUiState = run(*events).let { it.reply(it.message) }

        fixtureKind(t)?.let { kind -> return runAndSay(PlumbEvent.PickFixture(kind)) }

        clearKinds(raw, t)?.let { kinds ->
            return when {
                Regex("""\b(?:area|here|part|spot)\b""").containsMatchIn(t) -> runAndSay(PlumbEvent.MarkClear(kinds))
                else -> askWallClear(s, kinds)
            }
        }
        if (t.matches(MARK_CLEAR)) return runAndSay(PlumbEvent.MarkClear(ServiceKind.entries.toSet()))

        Regex("""^(?:go to |switch to |open )?(scan|design|install)(?: mode)?$""").find(t)?.let { m ->
            val mode = Mode.entries.first { it.name.equals(m.groupValues[1], ignoreCase = true) }
            return runAndSay(PlumbEvent.SetMode(mode))
        }

        catalogItem(s, t)?.let { id -> return runAndSay(PlumbEvent.PickItem(id)) }

        return when {
            t.matches(STATUS) -> s.reply(status(s))
            t.matches(HELP) -> s.reply(HELP_TEXT)
            t.matches(Regex("""^(?:undo note|remove (?:the )?(?:last )?note|take back (?:the|that) note|forget (?:that|the) note)$""")) -> runAndSay(PlumbEvent.RemoveLastNote)
            t.matches(Regex("""^(?:undo|undo that|remove (?:the )?last(?: fitting)?)$""")) ->
                runAndSay(if (s.infraHistory.lastOrNull()?.let { id -> s.claims.any { it.id == id } } == true) PlumbEvent.RemoveLastNote else PlumbEvent.RemoveLastFixture)
            t.matches(Regex("""^(?:draw|mark|add) (?:the )?walls(?: by hand)?$""")) -> runAndSay(PlumbEvent.DrawWalls(true))
            t.matches(Regex("""^stop drawing(?: walls)?$""")) -> runAndSay(PlumbEvent.DrawWalls(false))
            t.matches(Regex("""^close (?:the )?room$""")) -> runAndSay(PlumbEvent.CloseRoom)
            t.matches(Regex("""^(?:undo|remove) (?:the )?(?:last )?wall$""")) -> runAndSay(PlumbEvent.UndoManualWall)
            t.matches(Regex("""^(?:clear|remove|delete) (?:the )?(?:hand ?drawn |drawn )?walls$""")) -> runAndSay(PlumbEvent.ClearManualWalls)
            t.matches(Regex("""^(?:hide|stop showing) (?:the )?guess(?:es)?$""")) -> run(PlumbEvent.ShowGuesses(false)).reply("Guesses hidden.")
            t.matches(Regex("""^show (?:the )?guess(?:es)?$""")) -> run(PlumbEvent.ShowGuesses(true)).reply(zoneSummary(s.zones, s.selectedWallId))
            t.matches(Regex("""^(?:use )?(?:uk|british|bs 7671)(?: rules)?$""")) -> runAndSay(PlumbEvent.SetZoneRules(ZoneRules.BS_7671.id))
            t.matches(Regex("""^(?:use )?(?:eu|european|german|din|italian)(?: rules)?$""")) -> runAndSay(PlumbEvent.SetZoneRules(ZoneRules.DIN_18015_3.id))
            t.matches(Regex("""^(?:auto ?fill|fill (?:this |the )?wall)$""")) -> runAndSay(PlumbEvent.AutoFillWall)
            t.matches(Regex("""^trace (?:a )?(?:water )?pipe$""")) -> runAndSay(PlumbEvent.PickService(ServiceKind.WATER))
            t.matches(Regex("""^trace (?:a )?(?:power )?(?:cable|wire)$""")) -> runAndSay(PlumbEvent.PickService(ServiceKind.POWER))
            t.matches(Regex("""^(?:next step|step done|done with (?:this|the) step)$""")) -> runAndSay(PlumbEvent.CompleteStep).let { it.reply(stepText(it)) }
            t.matches(Regex("""^(?:previous step|go back|back)$""")) -> run(PlumbEvent.GoToStep(s.currentStep - 1)).let { it.reply(stepText(it)) }
            t.matches(Regex("""^(?:restart|reset) (?:the )?steps$""")) -> run(PlumbEvent.ResetSteps).let { it.reply(stepText(it)) }
            t.matches(Regex("""^(?:bring (?:the )?panels(?: here)?|come here)$""")) -> run(PlumbEvent.BringPanels).reply("Panels are in front of you.")
            t.matches(Regex("""^follow me$""")) -> runAndSay(PlumbEvent.SetPanelsFollow(true))
            t.matches(Regex("""^(?:stay|stay here|pin (?:the )?panels)$""")) -> runAndSay(PlumbEvent.SetPanelsFollow(false))
            t.matches(Regex("""^(?:delete|remove) (?:this|the|it|unit|selected)(?: unit)?$""")) -> runAndSay(PlumbEvent.DeleteSelected)
            t.matches(Regex("""^move (?:it )?left$""")) -> run(PlumbEvent.Nudge(-NUDGE_M)).reply("Moved 5 cm left.")
            t.matches(Regex("""^move (?:it )?right$""")) -> run(PlumbEvent.Nudge(NUDGE_M)).reply("Moved 5 cm right.")
            t.matches(Regex("""^(?:raise|move up)(?: it)?$""")) -> run(PlumbEvent.Raise(NUDGE_M)).reply("Raised 5 cm.")
            t.matches(Regex("""^(?:lower|move down)(?: it)?$""")) -> run(PlumbEvent.Raise(-NUDGE_M)).reply("Lowered 5 cm.")
            t.matches(Regex("""^(?:clear|delete) (?:the )?(?:layout|units|cabinets)$""")) -> runAndSay(PlumbEvent.ClearLayout)
            t.matches(Regex("""^(?:clear|delete) (?:the )?(?:traced )?(?:services|traces)$""")) -> runAndSay(PlumbEvent.ClearServices)
            t.matches(Regex("""^(?:clear|delete) (?:the )?(?:fittings|notes|infrastructure)$""")) -> runAndSay(PlumbEvent.ClearInfrastructure)
            else -> null
        }
    }

    private fun fixtureKind(t: String): FixtureKind? {
        val words = t.removePrefix("add ").removePrefix("mark ").removePrefix("a ").removePrefix("an ").removePrefix("the ").trim()
        return when {
            words.matches(Regex("""(?:power )?(?:socket|outlet|plug)s?(?: here)?""")) -> FixtureKind.SOCKET
            words.matches(Regex("""(?:light )?switch(?:es)?(?: here)?""")) -> FixtureKind.SWITCH
            words.matches(Regex("""wall (?:light|lamp)s?(?: here)?""")) -> FixtureKind.WALL_LIGHT
            words.matches(Regex("""(?:fuse ?box|consumer unit|breaker (?:box|panel)|distribution board)(?: here)?""")) -> FixtureKind.CONSUMER_UNIT
            words.matches(Regex("""(?:sink|tap|faucet|basin)(?: or tap)?s?(?: here)?""")) -> FixtureKind.SINK
            words.matches(Regex("""(?:toilet|wc)(?: here)?""")) -> FixtureKind.TOILET
            words.matches(Regex("""(?:shower|bath|bathtub)(?: or bath)?(?: here)?""")) -> FixtureKind.SHOWER
            words.matches(Regex("""(?:radiator|heater)s?(?: here)?""")) -> FixtureKind.RADIATOR
            else -> null
        }
    }

    /**
     * "no pipes in this wall", "there are no cables behind here"… → the kinds said to be absent.
     * Questions and replies that start with a bare "no" ("no, there are pipes…") never count.
     */
    private fun clearKinds(raw: String, t: String): Set<ServiceKind>? {
        if (raw.trim().endsWith("?") || t.matches(QUESTION)) return null
        if (t.startsWith("no ") && !t.matches(Regex("""^no (?:pipes?|cables?|wires?|water|power|wiring|plumbing|electric\w*)\b.*"""))) return null
        if (!Regex("""\b(?:no|nothing|never|isn't|aren't|not any)\b""").containsMatchIn(t)) return null
        val water = Regex("""\b(?:pipes?|water|plumbing|heating)\b""").containsMatchIn(t)
        val power = Regex("""\b(?:cables?|wires?|wiring|power|electric(?:al|ity)?)\b""").containsMatchIn(t)
        val nothing = Regex("""\bnothing (?:behind|in|inside|here)\b""").containsMatchIn(t)
        return when {
            water && power -> ServiceKind.entries.toSet()
            water -> setOf(ServiceKind.WATER)
            power -> setOf(ServiceKind.POWER)
            nothing -> ServiceKind.entries.toSet()
            else -> null
        }
    }

    /** "there are no sockets on this wall", "no taps here": the answer to "show me the fittings". */
    private fun noFittings(t: String): Boolean =
        Regex("""\b(?:no|none|nothing|not any|aren't any|isn't any)\b""").containsMatchIn(t) &&
            Regex("""\b(?:sockets?|outlets?|plugs?|switch(?:es)?|lights?|lamps?|fuse ?box(?:es)?|sinks?|taps?|faucets?|basins?|radiators?|heaters?|toilets?|showers?|baths?|fittings?)\b""").containsMatchIn(t)

    private fun catalogItem(s: PlumbUiState, t: String): String? {
        val name = t.removePrefix("add ").removePrefix("place ").removePrefix("a ").trim()
        return s.catalog.firstOrNull { normalise(it.name) == name }?.id
    }

    private fun status(s: PlumbUiState): String {
        val wall = s.selectedWall ?: return "No wall selected. ${s.room.walls.size} walls found; tap one to work on it."
        val fittings = s.fixtures.count { it.wallId == wall.id }
        return "Wall ${InstallPlanner.cm(wall.width)} × ${InstallPlanner.cm(wall.height)} cm: $fittings fitting(s), " +
            "${s.services.count { it.wallId == wall.id }} traced service(s), ${s.units.count { it.wallId == wall.id }} unit(s). " +
            zoneSummary(s.zones, wall.id)
    }

    private fun stepText(s: PlumbUiState): String = s.plan.steps.getOrNull(s.currentStep)?.let {
        "Step ${it.index + 1} of ${s.plan.steps.size}: ${it.title}. ${it.detail}"
    } ?: "No install steps yet. Add units in Design first."

    // --- helpers ------------------------------------------------------------------------------

    private fun PlumbUiState.withLine(line: AssistantLine): PlumbUiState =
        copy(assistant = assistant.copy(transcript = (assistant.transcript + line).takeLast(MAX_LINES)))

    private fun PlumbUiState.reply(text: String): PlumbUiState = withLine(AssistantLine(false, text))

    private fun PlumbUiState.survey(step: SurveyStep, suggestions: List<String>): PlumbUiState =
        copy(assistant = assistant.copy(step = step, suggestions = suggestions))

    internal fun normalise(text: String): String =
        text.lowercase().replace(Regex("""[^a-z0-9' ]"""), " ").replace(Regex("""\s+"""), " ").trim()
            .removePrefix("please ").removePrefix("plumb ").removeSuffix(" please").trim()

    private const val NUDGE_M = 0.05f
    const val THINKING = "One moment…"
    private const val FALLBACK = "I didn't catch that. Try \"socket\", \"no pipes in this wall\", \"next step\" or \"help\"."
    private val START = Regex("""^(?:find (?:the )?pipes and cables|start (?:the )?survey|i (?:have|don't have) no (?:map|plan)|i don't have a (?:map|plan)|survey (?:the |this )?room)$""")
    private val STOP = Regex("""^(?:stop|stop (?:the )?survey|cancel)$""")
    private val AT_WALL = Regex("""^(?:i'm at the wall|i am at the wall|here|ready|this one|this wall)$""")
    private val DONE = Regex("""^(?:done|that's all|that's it|no more|none|none here|nothing|no)$""")
    private val YES = Regex("""^(?:yes|yeah|yep|yes please|correct|confirm|that's right|i'm sure|yes i'm sure|sure)$""")
    private val NO = Regex("""^(?:no|nope|no thanks|cancel|don't|wait|not sure|i'm not sure)$""")
    private val KEEP = Regex("""^(?:no|nope|nothing|none|nothing to add|nothing else|no changes?|that's all|that's it|done|all good|looks good|keep (?:them|it|the guesses))$""")
    private val QUESTION = Regex("""^(?:is|are|isn't|aren't|do|does|did|can|could|would|will|what|where|why|how|which)\b.*""")
    private val NEXT_WALL = Regex("""^(?:next wall|another wall)$""")
    private val FINISH = Regex("""^(?:finish|finished|we're done|end survey)$""")
    private val MARK_CLEAR = Regex("""^mark (?:a )?clear area$""")
    private val STATUS = Regex("""^(?:what's in this wall|what is in this wall|status|where are the (?:pipes|cables))$""")
    private val HELP = Regex("""^(?:help|what can i say|what can you do)$""")
    private const val HELP_TEXT = "You can say: \"find pipes and cables\" to start a guided survey; \"socket\", \"switch\", \"sink\", \"radiator\" to mark fittings; " +
        "\"no pipes in this wall\" or \"mark a clear area\" to tell me what you know; \"scan\", \"design\", \"install\"; \"add wall cabinet 60\"; " +
        "\"fill this wall\"; \"draw walls\" when the headset found none; \"next step\"; \"move left\", \"raise\", \"delete this\"; \"bring panels here\"; \"what's in this wall?\"."
}
