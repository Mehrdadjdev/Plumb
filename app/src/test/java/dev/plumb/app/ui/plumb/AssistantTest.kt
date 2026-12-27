package dev.plumb.app.ui.plumb

import dev.plumb.app.data.catalog.LocalCatalogRepository
import dev.plumb.app.domain.geom.Quat
import dev.plumb.app.domain.geom.Vec3
import dev.plumb.app.domain.infra.FixtureKind
import dev.plumb.app.domain.model.PlaneFacing
import dev.plumb.app.domain.model.RawPlane
import dev.plumb.app.domain.model.RoomModel
import dev.plumb.app.domain.model.ServiceKind
import dev.plumb.app.domain.room.SurfaceFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTest {
    private val room = RoomModel(SurfaceFactory.build(listOf(
        RawPlane("back", "WALL", PlaneFacing.VERTICAL, Vec3(0f, 1.5f, -3f), Quat.IDENTITY, listOf(
            Vec3(-2f, -1.5f, 0f), Vec3(2f, -1.5f, 0f), Vec3(2f, 1.5f, 0f), Vec3(-2f, 1.5f, 0f),
        )),
    )))
    private val start = reduce(PlumbUiState(catalog = LocalCatalogRepository().items), PlumbEvent.RoomUpdated(room))
    private fun PlumbUiState.then(vararg events: PlumbEvent) = events.fold(this) { s, e -> reduce(s, e) }
    private fun PlumbUiState.say(vararg lines: String) = lines.fold(this) { s, l -> reduce(s, PlumbEvent.Say(l)) }

    /** The scenario from the brief: no map, the assistant guides, the user corrects a guess. */
    @Test
    fun guidedSurveyWithoutAMapEndsWithTheUsersCorrection() {
        var s = start.say("I have no map")
        assertEquals(SurveyStep.PICK_WALL, s.assistant.step)

        s = s.then(PlumbEvent.TapWall("back", Vec3(0f, 1.5f, -3f)))
        assertEquals("pointing at a wall moves the survey on", SurveyStep.SHOW_POWER, s.assistant.step)
        assertEquals(FixtureKind.SOCKET, s.fixtureTool)

        s = s.then(PlumbEvent.TapWall("back", Vec3(-1f, 0.3f, -3f)))
        s = s.say("switch").then(PlumbEvent.TapWall("back", Vec3(1.5f, 1.05f, -3f)))
        assertEquals(2, s.fixtures.size)
        assertTrue(s.assistant.lastReply!!.startsWith("Got the light switch"))

        s = s.say("done")
        assertEquals(SurveyStep.SHOW_WATER, s.assistant.step)
        s = s.then(PlumbEvent.TapWall("back", Vec3(0.5f, 0.85f, -3f)))
        s = s.say("that's all")
        assertEquals(SurveyStep.REVIEW, s.assistant.step)
        assertTrue(s.zones.any { it.kind == ServiceKind.WATER })
        assertTrue(s.zones.any { it.kind == ServiceKind.POWER })

        s = s.say("As far as I can remember there is no pipe behind this wall, I've seen behind it before.")
        assertTrue("a whole wall is only cleared after a yes", s.zones.any { it.kind == ServiceKind.WATER })
        assertTrue(s.assistant.lastReply!!.contains("yes", ignoreCase = true))
        s = s.say("yes")
        assertTrue(s.zones.none { it.kind == ServiceKind.WATER })
        assertTrue(s.zones.any { it.kind == ServiceKind.POWER })

        s = s.say("finish")
        assertEquals(SurveyStep.OFF, s.assistant.step)
        assertTrue(s.assistant.lastReply!!.contains("detector"))
        assertNull(s.fixtureTool)
    }

    @Test
    fun commandsDriveTheApp() {
        var s = start.say("go to install")
        assertEquals(Mode.INSTALL, s.mode)
        s = s.say("Add wall cabinet 60")
        assertEquals("wall60", s.selectedItemId)
        s = s.say("radiator")
        assertEquals(FixtureKind.RADIATOR, s.fixtureTool)
        s = s.say("use UK rules")
        assertEquals("bs7671", s.zoneRules.id)
        s = s.say("follow me")
        assertTrue(s.panelsFollow)
        s = s.say("bring panels here")
        assertEquals(1, s.panelRecall)
    }

    @Test
    fun unknownSpeechGetsAHintAndChangesNothing() {
        val s = start.say("make me a sandwich")
        assertTrue(s.assistant.lastReply!!.startsWith("I didn't catch that"))
        assertEquals(start.copy(assistant = s.assistant), s)
    }

    @Test
    fun clearingNeedsAWall() {
        val s = start.say("no cables in this wall")
        assertTrue(s.claims.isEmpty())
        assertTrue(s.assistant.lastReply!!.contains("Tap the wall"))
    }

    @Test
    fun transcriptIsBounded() {
        val s = (1..20).fold(start) { acc, i -> acc.say("help $i") }
        assertEquals(Assistant.MAX_LINES, s.assistant.transcript.size)
    }

    /**
     * Every event is either reachable by voice or deliberately excluded. Adding an event without
     * deciding fails to compile here (the `when` has no else branch).
     */
    private fun inReview(): PlumbUiState = start.say("find pipes and cables")
        .then(PlumbEvent.TapWall("back", Vec3(0f, 1.5f, -3f)), PlumbEvent.TapWall("back", Vec3(-1f, 0.3f, -3f)))
        .say("done").then(PlumbEvent.TapWall("back", Vec3(0.5f, 0.85f, -3f))).say("done")

    @Test
    fun looseOrNegatedPhrasesNeverClearAWall() {
        val review = inReview()
        assertEquals(SurveyStep.REVIEW, review.assistant.step)
        listOf(
            "nothing", "nothing to add", "no", "No, there are pipes in this wall", "no there are pipes in this wall",
            "Aren't there pipes here?", "is there no cable in this wall?",
        ).forEach { phrase ->
            val s = review.say(phrase)
            assertEquals("\"$phrase\" changed the notes", 0, s.claims.size)
            assertNull("\"$phrase\" asked to clear the wall", s.assistant.pendingWallClear)
            assertNull("\"$phrase\" started the clear tool", s.clearTool)
            assertEquals(review.zones, s.zones)
        }
        // Asked, then refused: nothing changes.
        val refused = review.say("no pipes in this wall", "no")
        assertEquals(0, refused.claims.size)
        assertNull(refused.assistant.pendingWallClear)
        assertTrue(refused.zones.any { it.kind == ServiceKind.WATER })
    }

    @Test
    fun sayingThereAreNoSocketsFinishesThatStepInsteadOfClearingTheWall() {
        val s = start.say("find pipes and cables").then(PlumbEvent.TapWall("back", Vec3(0f, 1.5f, -3f)))
            .say("there are no power sockets on this wall")
        assertEquals(SurveyStep.SHOW_WATER, s.assistant.step)
        assertEquals(0, s.claims.size)
        assertNull(s.assistant.pendingWallClear)
        assertEquals(SurveyStep.REVIEW, s.say("no taps or radiators here").assistant.step)
    }

    @Test
    fun afterNextWallAClaimNeedsTheNewWallFirst() {
        val s = inReview().say("next wall")
        assertNull("the finished wall is let go", s.selectedWallId)
        val t = s.say("no pipes in this wall")
        assertNull(t.assistant.pendingWallClear)
        assertEquals(0, t.claims.size)
    }

    @Test
    fun undoTakesBackTheLastNoteBeforeAnyFitting() {
        val review = inReview()
        val noted = review.say("no pipes in this wall", "yes")
        assertEquals(1, noted.claims.size)
        val undone = noted.say("undo")
        assertEquals(0, undone.claims.size)
        assertEquals("fittings are untouched", review.fixtures, undone.fixtures)
        assertEquals(review.zones, undone.zones)
        assertEquals(review.fixtures.size - 1, undone.say("undo").fixtures.size)
    }

    @Test
    fun undoWalksBackNotesAndFittingsInTheOrderTheyWereAdded() {
        val review = inReview()
        val twoNotes = review.say("no pipes in this wall", "yes", "no cables in this wall", "yes")
        assertEquals(2, twoNotes.claims.size)
        val back = twoNotes.say("undo", "undo")
        assertEquals("both notes go before any fitting", 0, back.claims.size)
        assertEquals(review.fixtures, back.fixtures)
    }

    @Test
    fun aPendingWallQuestionIsDroppedWhenTheUserPointsElsewhere() {
        val asked = inReview().say("no pipes in this wall")
        assertTrue(asked.assistant.pendingWallClear != null)
        val moved = asked.then(PlumbEvent.SetMode(Mode.INSTALL))
        assertNull(moved.assistant.pendingWallClear)
        assertEquals(0, moved.say("yes").claims.size)
    }

    @Test
    fun everyEventIsReachableByVoiceOrExcludedOnPurpose() {
        fun phrase(e: PlumbEvent): String? = when (e) {
            is PlumbEvent.SetMode -> "design"
            is PlumbEvent.PickItem -> "add base cabinet 60"
            is PlumbEvent.Nudge -> "move left"
            is PlumbEvent.Raise -> "raise"
            PlumbEvent.DeleteSelected -> "delete this"
            PlumbEvent.ClearLayout -> "clear layout"
            is PlumbEvent.PickService -> "trace pipe"
            PlumbEvent.ClearServices -> "clear services"
            PlumbEvent.AutoFillWall -> "fill this wall"
            is PlumbEvent.SetPanelsFollow -> "follow me"
            PlumbEvent.BringPanels -> "bring panels here"
            is PlumbEvent.GoToStep -> "previous step"
            PlumbEvent.CompleteStep -> "next step"
            PlumbEvent.ResetSteps -> "reset steps"
            is PlumbEvent.PickFixture -> "socket"
            PlumbEvent.RemoveLastFixture -> "undo"
            PlumbEvent.RemoveLastNote -> "remove the last note"
            is PlumbEvent.DrawWalls -> "draw walls"
            PlumbEvent.CloseRoom -> "close the room"
            PlumbEvent.UndoManualWall -> "undo wall"
            PlumbEvent.ClearManualWalls -> "clear hand drawn walls"
            is PlumbEvent.MarkClear -> "mark a clear area"
            is PlumbEvent.DeclareWallClear -> "no pipes in this wall"
            PlumbEvent.ClearInfrastructure -> "clear fittings"
            is PlumbEvent.SetZoneRules -> "use uk rules"
            is PlumbEvent.ShowGuesses -> "hide guesses"
            // Need a pointed-at place or come from the platform, not from speech.
            is PlumbEvent.PermissionResult, is PlumbEvent.ScanStatusChanged, is PlumbEvent.RoomUpdated,
            is PlumbEvent.TapWall, is PlumbEvent.SelectWall, is PlumbEvent.SelectUnit,
            is PlumbEvent.RestoreLayout, is PlumbEvent.Say, is PlumbEvent.LaunchFloor, is PlumbEvent.NudgeFloor,
            is PlumbEvent.Interpreted, is PlumbEvent.SetSmart -> null
        }
        val samples = listOf(
            PlumbEvent.SetMode(Mode.DESIGN), PlumbEvent.PickItem("base60"), PlumbEvent.Nudge(0f), PlumbEvent.Raise(0f),
            PlumbEvent.DeleteSelected, PlumbEvent.ClearLayout, PlumbEvent.PickService(ServiceKind.WATER), PlumbEvent.ClearServices,
            PlumbEvent.AutoFillWall, PlumbEvent.SetPanelsFollow(true), PlumbEvent.BringPanels, PlumbEvent.GoToStep(0),
            PlumbEvent.CompleteStep, PlumbEvent.ResetSteps, PlumbEvent.PickFixture(FixtureKind.SOCKET), PlumbEvent.RemoveLastFixture, PlumbEvent.RemoveLastNote,
            PlumbEvent.DrawWalls(true), PlumbEvent.CloseRoom, PlumbEvent.UndoManualWall, PlumbEvent.ClearManualWalls,
            PlumbEvent.MarkClear(emptySet()), PlumbEvent.DeclareWallClear(emptySet()), PlumbEvent.ClearInfrastructure,
            PlumbEvent.SetZoneRules("x"), PlumbEvent.ShowGuesses(false),
        )
        val withWall = start.then(PlumbEvent.SelectWall("back"))
        samples.forEach { e ->
            val p = phrase(e)!!
            val s = withWall.say(p)
            assertTrue("\"$p\" was not understood", !s.assistant.lastReply.orEmpty().startsWith("I didn't catch that"))
        }
    }
}
