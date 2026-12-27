package dev.plumb.app.ui.plumb

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.room.RoomBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeCommandsTest {
    private val room = RoomBuilder.build(
        listOf(RawPlane("back", "WALL", PlaneFacing.VERTICAL, Vec3(0f, 1.5f, -3f), Quat.IDENTITY,
            listOf(Vec3(-2f, -1.5f, 0f), Vec3(2f, -1.5f, 0f), Vec3(2f, 1.5f, 0f), Vec3(-2f, 1.5f, 0f)))),
        emptyList(), listOf(Vec3(0f, 1.5f, 0f)),
    )
    private val base = reduce(PlumbUiState(catalog = LocalCatalogRepository().items), PlumbEvent.RoomUpdated(room))
    private val smart = reduce(base, PlumbEvent.SetSmart(true))
    private val wallId = room.walls.single().id
    private fun PlumbUiState.then(vararg events: PlumbEvent) = events.fold(this) { s, e -> reduce(s, e) }
    private val fallback = "I didn't catch that"

    @Test
    fun everyCommandClaudeMaySendIsOneTheAssistantUnderstands() {
        val onWall = base.then(PlumbEvent.TapWall(wallId, Vec3(0f, 1.5f, -3f)))
        // Dialogue words only make sense at some point of the conversation: try each such point.
        val pickWall = onWall.then(PlumbEvent.Say("find pipes and cables"))
        val showPower = pickWall.then(PlumbEvent.Say("this wall"))
        val review = showPower.then(PlumbEvent.Say("done"), PlumbEvent.Say("done"))
        val dialogue = listOf(pickWall, showPower, review)
        ClaudeCommands.commands(base).forEach { c ->
            val starts = if (c in ClaudeCommands.DIALOGUE) dialogue else listOf(onWall)
            val replies = starts.map { it.then(PlumbEvent.Say(c)).assistant.lastReply.orEmpty() }
            assertTrue("\"$c\" is not understood: $replies", replies.any { !it.startsWith(fallback) })
        }
    }

    @Test
    fun withoutClaudeAnUnknownSentenceGetsTheUsualFallback() {
        val s = base.then(PlumbEvent.Say("could you pop a cupboard over there"))
        assertTrue(s.assistant.lastReply!!.startsWith(fallback))
        assertNull(s.assistant.thinkingAbout)
    }

    @Test
    fun withClaudeAnUnknownSentenceWaitsThenRunsItsCommands() {
        val heard = "I want to put a 60 wall cupboard on this wall"
        val waiting = smart.then(PlumbEvent.Say(heard))
        assertEquals(Assistant.THINKING, waiting.assistant.lastReply)
        assertEquals(heard, waiting.assistant.thinkingAbout)

        val done = waiting.then(PlumbEvent.Interpreted(heard, Interpretation(listOf("design", "add wall cabinet 60"), "Tap the wall where it goes.")))
        assertEquals(Mode.DESIGN, done.mode)
        assertEquals("wall60", done.selectedItemId)
        assertNull(done.assistant.thinkingAbout)
        val lines = done.assistant.transcript.map { it.text }
        assertFalse("the waiting line goes", Assistant.THINKING in lines)
        assertTrue("Claude's reply is shown", "Tap the wall where it goes." in lines)
        assertEquals("the user's words appear once; commands are not echoed", 1, done.assistant.transcript.count { it.fromUser })
    }

    @Test
    fun aLateAnswerIsDroppedWhenTheUserHasMovedOn() {
        val waiting = smart.then(PlumbEvent.Say("put something nice there"))
        val movedOn = waiting.then(PlumbEvent.Say("help"))
        assertNull(movedOn.assistant.thinkingAbout)
        val late = movedOn.then(PlumbEvent.Interpreted("put something nice there", Interpretation(listOf("clear layout"), "Cleared.")))
        assertEquals(movedOn, late)
    }

    @Test
    fun aWholeWallNoteFromClaudeStillWaitsForTheUsersYes() {
        val withSocket = smart.then(
            PlumbEvent.TapWall(wallId, Vec3(0f, 1.5f, -3f)), PlumbEvent.PickFixture(dev.plumb.app.domain.infra.FixtureKind.SOCKET),
            PlumbEvent.TapWall(wallId, Vec3(0.5f, 0.7f, -3f)),
        )
        assertTrue(withSocket.zones.isNotEmpty())
        val heard = "honestly I already checked there's no wiring in there"
        val asked = withSocket.then(
            PlumbEvent.Say(heard),
            // "yes" is never Claude's to send, and nothing after the question runs before the user answers.
            PlumbEvent.Interpreted(heard, Interpretation(listOf("no cables in this wall", "yes", "next wall"), "Okay.")),
        )
        assertNotNull("Plumb asks before clearing the wall", asked.assistant.pendingWallClear)
        assertTrue(asked.assistant.lastReply!!.contains("?"))
        assertTrue("guesses are still there", asked.zones.isNotEmpty())
        val confirmed = asked.then(PlumbEvent.Say("yes"))
        assertTrue(confirmed.zones.none { it.wallId == wallId && it.kind == dev.plumb.app.domain.model.ServiceKind.POWER })
    }

    @Test
    fun unknownCommandsAreDroppedAndErrorsAreShown() {
        val heard = "do a backflip"
        val waiting = smart.then(PlumbEvent.Say(heard))
        val nothing = waiting.then(PlumbEvent.Interpreted(heard, Interpretation(listOf("rm -rf", "drill here"), null)))
        assertTrue(nothing.assistant.lastReply!!.startsWith(fallback))
        val failed = waiting.then(PlumbEvent.Interpreted(heard, Interpretation(emptyList(), null, "no connection")))
        assertTrue(failed.assistant.lastReply!!.contains("no connection"))
    }

    @Test
    fun theToolSchemaListsEveryCommandAndIsStrict() {
        @Suppress("UNCHECKED_CAST")
        val props = ClaudeCommands.inputSchema(base)["properties"] as Map<String, Map<String, Any>>
        @Suppress("UNCHECKED_CAST")
        val enum = (props.getValue("commands")["items"] as Map<String, Any>)["enum"] as List<String>
        assertEquals(ClaudeCommands.commands(base), enum)
        assertTrue("add wall cabinet 60" in enum)
        assertEquals(false, ClaudeCommands.inputSchema(base)["additionalProperties"])
        val context = ClaudeCommands.context(smart, "hello")
        assertTrue(context.contains("Walls: 1"))
        assertTrue(context.endsWith("The user said: \"hello\""))
    }

    @Test
    fun claudeCannotDeleteUndoOrHideGuesses() {
        val allowed = ClaudeCommands.commands(base)
        ClaudeCommands.USER_ONLY.forEach { assertFalse("\"$it\" must not be Claude's to send", it in allowed) }
        val withUnit = smart.then(PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.PickItem("wall60"), PlumbEvent.TapWall(wallId, Vec3(0f, 1.8f, -3f)))
        assertEquals(1, withUnit.units.size)
        val heard = "get rid of all of it"
        val after = withUnit.then(
            PlumbEvent.Say(heard),
            PlumbEvent.Interpreted(heard, Interpretation(listOf("clear layout", "delete this", "hide guesses"), "Say \"clear layout\" to remove them.")),
        )
        assertEquals("units stay", 1, after.units.size)
        assertEquals("Say \"clear layout\" to remove them.", after.assistant.lastReply)
        // The user's own words still work.
        assertTrue(after.then(PlumbEvent.Say("clear layout")).units.isEmpty())
    }

    @Test
    fun anAnswerIsDroppedWhenTheSelectionChangedMeanwhile() {
        val heard = "could you sort out the wiring bit for me"
        val waiting = smart.then(PlumbEvent.TapWall(wallId, Vec3(0f, 1.5f, -3f)), PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.Say(heard))
        assertEquals(Assistant.THINKING, waiting.assistant.lastReply)
        val switched = waiting.then(PlumbEvent.SetMode(Mode.INSTALL))
        val late = switched.then(PlumbEvent.Interpreted(heard, Interpretation(listOf("no cables in this wall"), "Okay.")))
        assertNull(late.assistant.pendingWallClear)
        assertNull(late.assistant.thinkingAbout)
        assertTrue(late.assistant.lastReply!!.startsWith("You moved on"))
    }
}
