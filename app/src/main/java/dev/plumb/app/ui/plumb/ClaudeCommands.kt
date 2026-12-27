package dev.plumb.app.ui.plumb

import dev.plumb.app.domain.install.InstallPlanner

/**
 * Claude as an interpreter in front of the rule-based [Assistant]: it turns loose speech into the
 * short commands the assistant already understands, and the assistant runs them. So every safety
 * rule stays in one place: a whole-wall "no pipes" still waits for a "yes", a guess is never called
 * safe, and Claude cannot do anything the app's own buttons can't.
 *
 * Everything here is plain Kotlin (no SDK, no network) so it is unit-tested; the SDK call lives in
 * `platform/ai/ClaudeInterpreter`.
 */
object ClaudeCommands {
    const val TOOL_NAME = "run_commands"
    const val MAX_COMMANDS = 6

    /** Commands that only mean something inside the guided survey. */
    val DIALOGUE = listOf("this wall", "done", "next wall", "finish", "stop")

    /**
     * Commands that delete work or hide warnings without a further tap or "yes". Never sent on
     * Claude's reading of loose speech: the user says them in their own words (the rules catch them).
     */
    val USER_ONLY = listOf(
        "clear layout", "clear services", "clear drawn walls", "delete this", "undo", "undo note", "undo wall",
        "hide guesses", "restart steps", "yes", "no",
    )

    private val FIXED = listOf(
        "scan", "design", "install",
        "find pipes and cables", "what's in this wall", "help",
        "socket", "switch", "wall light", "fuse box", "sink", "toilet", "shower", "radiator",
        "no pipes in this wall", "no cables in this wall", "no pipes in this area", "no cables in this area", "mark a clear area",
        "show guesses", "use uk rules", "use eu rules",
        "fill this wall", "move left", "move right", "raise", "lower",
        "trace water pipe", "trace power cable",
        "next step", "previous step",
        "draw walls", "stop drawing", "close room",
        "bring panels here", "follow me", "stay",
    )

    /** Every command Claude may send, for this catalog. */
    fun commands(state: PlumbUiState): List<String> =
        FIXED + DIALOGUE + state.catalog.map { "add ${Assistant.normalise(it.name)}" }

    val SYSTEM_PROMPT = """
        You are the voice assistant of Plumb, a mixed-reality app on a headset. The user plans cabinets and shelves on real walls, marks the
        sockets, switches and taps they can see, and Plumb guesses where cables and pipes probably run. Users speak casually and speech
        recognition makes mistakes.

        Your only way to act is the $TOOL_NAME tool. Call it exactly once per message. Put the commands that do what the user asked, in order,
        in "commands", choosing only from the allowed list. Put one or two short plain sentences for the user in "reply"; it may be read aloud,
        so no lists, markdown or emoji.

        Rules:
        - If nothing in the list does what the user wants, send no commands and say in "reply" what they can do instead (often: a tap on the wall).
        - Placing a unit needs a tap: "add <unit>" only picks it, so tell the user to tap the wall where it goes.
        - Marking a fitting ("socket", "sink", ...) picks the tool; the user then taps where it is on the wall.
        - Never say a wall or a spot is safe to drill. Guessed zones are guesses; an empty wall does not mean there is nothing in it.
          A whole-wall note ("no cables in this wall") makes Plumb ask the user to confirm; do not say it is done.
        - Deleting, undoing, clearing or hiding guesses is not in the list on purpose. If the user wants that, tell them the exact
          words to say: "clear layout", "clear services", "clear drawn walls", "delete this", "undo", "undo wall", "hide guesses",
          "restart steps".
        - Do not invent measurements or what is behind the wall.
        - If the user only asks a question, answer briefly from the context, with a command such as "what's in this wall" if it helps.
    """.trimIndent()

    /** A short picture of the app for the model: what is on screen and what was just said. */
    fun context(state: PlumbUiState, heard: String): String = buildString {
        appendLine("Mode: ${state.mode.name.lowercase()}.")
        appendLine("Walls: ${state.room.walls.size}${if (state.manualWalls.isNotEmpty()) " (${state.manualWalls.size} drawn by hand)" else ""}.")
        state.selectedWall?.let { appendLine("Selected wall: ${InstallPlanner.cm(it.width)} × ${InstallPlanner.cm(it.height)} cm.") }
            ?: appendLine("No wall selected.")
        appendLine("Units: ${state.units.size}. Fittings marked: ${state.fixtures.size}. Traced services: ${state.services.size}. Guessed zones: ${state.zones.size}.")
        if (state.wallTool) appendLine("Drawing walls by hand is on.")
        state.fixtureTool?.let { appendLine("Marking tool: ${it.label}.") }
        if (state.assistant.step != SurveyStep.OFF) appendLine("Guided survey step: ${state.assistant.step.name.lowercase().replace('_', ' ')}.")
        if (state.mode == Mode.INSTALL && state.plan.steps.isNotEmpty()) appendLine("Install step ${state.currentStep + 1} of ${state.plan.steps.size}.")
        appendLine("Units in the catalog: ${state.catalog.joinToString { it.name }}.")
        val recent = state.assistant.transcript.dropLast(1).takeLast(4)
        if (recent.isNotEmpty()) {
            appendLine("Recent conversation:")
            recent.forEach { appendLine("${if (it.fromUser) "User" else "Plumb"}: ${it.text}") }
        }
        append("The user said: \"").append(heard.replace('"', '\'')).append('"')
    }

    /** JSON schema of the tool input (strict: every property required, nothing extra). */
    fun inputSchema(state: PlumbUiState): Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "commands" to mapOf(
                "type" to "array",
                "description" to "Commands to run in order; empty when nothing fits.",
                "items" to mapOf("type" to "string", "enum" to commands(state)),
            ),
            "reply" to mapOf("type" to "string", "description" to "One or two short sentences for the user."),
        ),
        "required" to listOf("commands", "reply"),
        "additionalProperties" to false,
    )

    /** Keeps only allowed commands, in order, at most [MAX_COMMANDS]. */
    fun sanitise(state: PlumbUiState, raw: List<String>): List<String> {
        val allowed = commands(state).toSet()
        return raw.map { it.trim().lowercase() }.filter { it in allowed }.take(MAX_COMMANDS)
    }

    /** What the answer was about: if any of this changes while Claude thinks, the answer is dropped. */
    fun situation(state: PlumbUiState): String =
        listOf(state.mode.name, state.selectedWallId, state.selectedUnitId, state.assistant.step.name).joinToString("|")
}

/** What Claude made of one utterance. [error] is set when the call failed. */
data class Interpretation(val commands: List<String>, val reply: String?, val error: String? = null)
