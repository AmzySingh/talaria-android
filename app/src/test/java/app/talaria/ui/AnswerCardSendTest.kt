package app.talaria.ui

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.talaria.chat.ChatModel
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.FormattingNote
import app.talaria.run.ModelChoice
import app.talaria.run.send
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Answer cards in the chat: a button sends its words once, after 5 s in which it can be undone, and only while the card is the newest reply of a
 * chat where nothing else goes on (docs/SENDING.md). The box is never touched. Off, a block is text and nothing here exists.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class AnswerCardSendTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private val words = "Most of it is old build images."
    private fun block(vararg buttons: String) = "```talaria-card\ntitle: Disk on ci-1\nfact: Used | 94% of 200 GB\n${buttons.joinToString("") { "button: $it\n" }}```"
    private val first = "Remove the old images"; private val second = "Show me the list first"
    private val reply = "$words\n\n" + block(first, second)

    private fun tags(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun hasTag(tag: String) = tags(tag) > 0
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    /** Real time passes (the wait is timed by it), and the phone's own clock with it. */
    private fun passes(ms: Long) { val end = System.currentTimeMillis() + ms; compose.waitUntil(ms + 5000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); System.currentTimeMillis() >= end } }
    /** The card has stood still for long enough. */
    private fun still() { compose.mainClock.advanceTimeBy(300); compose.waitForIdle(); passes(800); compose.waitForIdle() }

    private lateinit var h: UiHarness
    private lateinit var sid: String
    private lateinit var nav: Navigator
    private val model get() = h.graph.runs.shownBy(chatKey("agent-0", sid)).filterIsInstance<ChatModel>().first()
    private fun onMain(f: () -> Unit) { compose.runOnUiThread(f); compose.waitForIdle() }

    private fun open(answer: String = reply, on: Boolean = true, undoMs: Long = 1500, timing: app.talaria.run.Timing = app.talaria.run.Timing(undoMs = undoMs), earlier: Boolean = false) {
        sid = with(local) { newSession("Web server").also { if (earlier) { it.addMessage(msg("user", "Is it up?")); it.addMessage(msg("assistant", "Yes, since Monday.")) }; it.addMessage(msg("user", "Why is it full?")); it.addMessage(msg("assistant", answer)) } }.id
        h = UiHarness("Local" to local, timing = timing); nav = Navigator(Screen.List)
        if (on) { h.write { updateSettings { it.copy(answerCards = true) } }; until { h.graph.answerCards.value } }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has(words) }; still()
    }
    private fun tap(i: Int = 0) { compose.onNodeWithTag("cardButton$i").performClick(); compose.waitForIdle() }
    private val live get() = hasTag("cardButton0")
    private fun inputs() = local.runs.values.map { it.input }
    private fun box() = h.graph.drafts[chatKey("agent-0", sid)].text
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.waitForIdle() }
    private fun says(label: String) = compose.onAllNodes(hasContentDescription(label, substring = true)).fetchSemanticsNodes().isNotEmpty()
    /** Well past the wait, and the send it would have started. */
    private fun nothingWent() { passes(5200); assertEquals("nothing was sent", emptyList<String>(), inputs()) }

    // ---- the send ----

    @Test fun aTapWaitsThenSendsItsWordsOnceAndTheBoxKeepsItsOwn() {
        open(); type("half a thought")
        assertTrue(says("Send: $first")); assertTrue(has("A tap sends these words as your message."))
        tap()
        assertTrue("Undo, also for an agent without undo send", hasTag("cardUndo")); assertTrue(says("Sending in a few seconds. Undo.")); assertTrue(has("Sending your message…"))
        assertEquals("nothing has left the phone", emptyList<String>(), inputs())
        until { local.runs.isNotEmpty() }; passes(1500)
        assertEquals(listOf(first), inputs()); assertEquals("half a thought", box())
        assertFalse("no button any more", live); assertFalse(hasTag("cardUndo")); assertEquals(1, tags("cardChosen")); assertEquals(1, tags("cardOption"))
        assertEquals("one request, with one key", 1, local.requests("POST", "/v1/runs").count { it.path == "/v1/runs" })
    }

    @Test fun undoSendsNothingAndTheButtonsAreBack() {
        open(); type("half a thought"); tap(1); still()
        compose.onNodeWithTag("cardUndo").performClick(); compose.waitForIdle()
        assertFalse(hasTag("cardUndo")); assertTrue(live); nothingWent()
        assertTrue(live); assertEquals("half a thought", box())
        tap(1); until { local.runs.isNotEmpty() }; passes(500); assertEquals("and it can be tapped again", listOf(second), inputs())
    }

    /** "Oops": no pause of any kind stands before an Undo. */
    @Test fun undoWorksStraightAfterTheTap() {
        open(); tap(); compose.onNodeWithTag("cardUndo").performClick(); compose.waitForIdle(); assertFalse(hasTag("cardUndo")); nothingWent(); assertTrue(live)
    }
    @Test fun undoWorksAfterTheCardWasMoved() {
        open(long, undoMs = 5000); tap(); still(); val was = top("cardGoing"); drag(40f); assertTrue("it moved", top("cardGoing") != was)
        compose.onNodeWithTag("cardUndo").performClick(); compose.waitForIdle(); assertFalse(hasTag("cardUndo")); nothingWent()
    }
    /** The chat still glides after a flick: the list takes that finger for itself, to stop. It is Undo's all the same. */
    @Test fun undoWorksWhileTheCardMoves() { undoneAsItGlides(holds = 40) }
    @Test fun alsoWithALongPress() { undoneAsItGlides(holds = 1200) }
    private fun undoneAsItGlides(holds: Long) {
        open(long, undoMs = 5000); tap(); still(); compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("conversation").performTouchInput { down(androidx.compose.ui.geometry.Offset(width / 2f, height * 0.2f)); repeat(6) { advanceEventTime(16); moveBy(androidx.compose.ui.geometry.Offset(0f, 14f)) }; up() }
        compose.mainClock.advanceTimeBy(48); val was = top("cardGoing"); compose.mainClock.advanceTimeBy(16); assertTrue("it moves", top("cardGoing") != was)
        pressUndo(holds)
    }
    /** It is undone as the finger comes down. The card's button is live again under that finger: lifting it, soon or late, presses nothing. */
    @Test fun theFingerThatUndidItPressesNothingElse() { open(undoMs = 5000); tap(); still(); pressUndo(holds = 40) }
    @Test fun norAfterALongPress() { open(undoMs = 5000); tap(); still(); pressUndo(holds = 1200) }
    private fun pressUndo(holds: Long) {
        val at = node("cardUndo").boundsInRoot.center
        compose.onNodeWithTag("cardUndo").performTouchInput { down(center) }
        compose.mainClock.autoAdvance = true; compose.waitForIdle(); assertFalse("at once, the finger still down", hasTag("cardUndo"))
        assertTrue("the button is there again", live); assertTrue("and under the finger", node("cardButton0").boundsInRoot.contains(at))
        passes(holds); compose.onNodeWithTag("conversation").performTouchInput { advanceEventTime(holds); up() }; compose.waitForIdle()
        assertFalse("no second wait", hasTag("cardUndo")); assertTrue(live); passes(1000); nothingWent()
    }

    /** The finger slides a little before it lifts, as fingers do. */
    @Test fun norAfterASmallSlide() {
        open(undoMs = 5000); tap(); still(); compose.onNodeWithTag("cardUndo").performTouchInput { down(center) }; compose.waitForIdle(); assertFalse(hasTag("cardUndo"))
        passes(700); compose.onNodeWithTag("conversation").performTouchInput { repeat(4) { advanceEventTime(30); moveBy(androidx.compose.ui.geometry.Offset(-3f, -4f)) }; advanceEventTime(700); up() }; compose.waitForIdle()
        assertFalse(hasTag("cardUndo")); assertTrue(live); nothingWent()
    }
    /** TalkBack's double tap is no finger on Undo: it asks for its action. */
    @Test fun aScreenReadersTapUndoesIt() {
        open(undoMs = 5000); tap(); compose.onNodeWithTag("cardUndo").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle(); assertFalse(hasTag("cardUndo")); nothingWent()
    }

    // ---- only while its Undo can be seen ----

    private val long get() = (1..60).joinToString("\n\n") { "Line $it of what was found." } + "\n\n$reply"
    private fun node(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().first()
    private fun top(tag: String) = node(tag).positionInRoot.y
    /** A finger takes the chat's words down by [px], as when the reader looks further up, and lets go once it stands still. */
    private fun drag(px: Float) {
        compose.onNodeWithTag("conversation").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width / 2f, height * 0.1f)); moveBy(androidx.compose.ui.geometry.Offset(0f, viewConfiguration.touchSlop + 1f)); moveBy(androidx.compose.ui.geometry.Offset(0f, px - 1f))
            repeat(5) { advanceEventTime(100); moveBy(androidx.compose.ui.geometry.Offset.Zero) }; up()
        }
        compose.waitForIdle()
    }

    @Test fun scrolledOutOfSightItIsTakenBack() {
        open(long, undoMs = 4000); tap(); repeat(2) { drag(1000f) }; until { has("Not sent: Undo was out of sight.") }; nothingWent()
    }
    /** Only the empty room above the word is left: no letter of it can be read. */
    @Test fun theRoomAboveTheWordIsNotUndo() {
        open(long, undoMs = 5000); tap(1); val list = node("conversation").boundsInRoot
        drag(list.bottom - top("cardUndo") - 24f); val left = list.bottom - top("cardUndo"); assertTrue("$left", left in 10f..26f)
        until { has("Not sent: Undo was out of sight.") }; nothingWent()
    }
    /** Scrolled up a little, "Outline | Jump to latest" would lie on Undo and take its tap: it isn't there while a card waits. */
    @Test @Config(sdk = [34], qualifiers = "w320dp-h640dp-night-xxhdpi", application = TestApp::class) fun nothingLiesOnUndo() {
        open((1..60).joinToString("\n\n") { "Line $it of what was found." } + "\n\n$words\n\n" + block(first, second, "Leave it for now", "Look at the logs"), undoMs = 8000, earlier = true)
        tap(); val list = node("conversation").boundsInRoot; val d = compose.density.density
        drag(list.bottom - 34 * d - node("cardUndo").boundsInRoot.center.y); val at = node("cardUndo").boundsInRoot.center
        assertTrue("where the pill stands: ${(list.bottom - at.y) / d}", (list.bottom - at.y) / d in 24f..44f); assertFalse(hasTag("jumpLatest") || hasTag("jumpOutline"))
        compose.onNodeWithTag("conversation").performTouchInput { down(at - list.topLeft); advanceEventTime(40); up() }; compose.waitForIdle()
        assertEquals("Undo had the tap", null, model.cardWait); assertTrue("it stands there else", hasTag("jumpLatest") && hasTag("jumpOutline")); passes(3500); nothingWent()
    }
    /** Less than half of Undo is left above the box: still there, so it goes. */
    @Test fun partlyInSightItGoes() {
        open(long, undoMs = 4000); tap(1); val list = node("conversation").boundsInRoot
        drag(list.bottom - top("cardUndo") - 40f); val left = list.bottom - top("cardUndo"); assertTrue("$left", left in 5f..60f && left < node("cardUndo").size.height)
        until { local.runs.isNotEmpty() }; passes(500); assertEquals(listOf(second), inputs())
    }
    /** In large text Undo stands under the words: they still show, and it doesn't. */
    @Test fun inLargeTextItIsUndoThatHasToBeSeen() {
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        open(long, undoMs = 5000); tap(1); val list = node("conversation").boundsInRoot
        drag(list.bottom - top("cardUndo") + 10f); assertTrue("no part of Undo shows", top("cardUndo") >= list.bottom); assertTrue("the words do", top("cardGoing") < list.bottom - 40f)
        until { has("Not sent: Undo was out of sight.") }; nothingWent()
    }
    /** The box pulled up over the whole screen: the chat isn't drawn, and its list still tells of the rows it had. */
    @Test fun underTheWholeWritingDeskItIsTakenBack() {
        open(undoMs = 5000); type("half a thought"); tap()
        compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle()
        compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle(); assertFalse("the chat isn't drawn", hasTag("conversation"))
        until { has("Not sent: Undo was out of sight.") }; nothingWent(); assertEquals("half a thought", box())
    }

    @Test fun tappedTwiceItGoesOnce() { open(); twoTapsAtOnce(compose.onNodeWithTag("cardButton0")); until { local.runs.isNotEmpty() }; passes(3000); assertEquals(listOf(first), inputs()) }

    @Test fun oneWaitsAtATime() {
        open(undoMs = 5000); type("and another thing"); tap(); still() // the buttons have just changed: a tap at once isn't one ([aTapOnACardThatJustMovedDoesNothing])
        tap(1); until { has("A message is about to go. Undo it first.") }
        compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
        until { local.runs.isNotEmpty() }; passes(2500)
        assertEquals("only the first", listOf(first), inputs()); assertTrue(has("and another thing")); assertEquals("and the box kept its words", "and another thing", box())
    }

    @Test fun whileTheBoxWaitsACardDoesNot() {
        open(undoMs = 3000); h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }
        type("restart nginx"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); assertTrue(hasTag("undoSend"))
        onMain { model.sendCard(reply, first) { true } }
        until { has("A message is about to go. Undo it first.") }; assertFalse(hasTag("cardUndo"))
        until { local.runs.isNotEmpty() }; passes(1500); assertEquals(listOf("restart nginx"), inputs())
    }

    /** Neither a word that isn't on the card, nor one of an older card. */
    @Test fun onlyWhatStandsOnItIsSent() { open(); onMain { model.sendCard(reply, "Delete everything") { true }; model.sendCard("$words\n\n" + block("Delete everything"), "Delete everything") { true } }; assertFalse(hasTag("cardUndo")); nothingWent() }

    // ---- taken back ----

    @Test fun leavingTheChatTakesItBack() { open(); tap(); compose.onNodeWithContentDescription("Back to chats").performClick(); compose.waitForIdle(); nothingWent() }
    @Test fun anotherScreenTakesItBack() { open(); tap(); onMain { nav.push(Screen.Settings) }; nothingWent() }
    @Test fun theLockTakesItBack() { open(); tap(); onMain { h.graph.lock.known.value = true; h.graph.locked.value = true }; nothingWent() }
    @Test fun aSheetTakesItBack() { open(); tap(); compose.onNodeWithContentDescription("Chat options").performClick(); compose.waitForIdle(); nothingWent() }
    @Test fun findTakesItBack() {
        open(undoMs = 4000); tap(); onMain { model.undoSend() }; compose.onNodeWithContentDescription("Chat options").performClick(); compose.waitForIdle()
        until { has("Find in chat") }; compose.onNodeWithText("Find in chat").performClick(); compose.waitForIdle(); assertFalse("nor can it be tapped there", live); nothingWent()
    }
    @Test fun theAppPutAwayTakesItBack() {
        val owner = object : androidx.lifecycle.LifecycleOwner { override val lifecycle = androidx.lifecycle.LifecycleRegistry(this) }
        sid = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Why is it full?")); it.addMessage(msg("assistant", reply)) } }.id
        h = UiHarness("Local" to local, timing = app.talaria.run.Timing(undoMs = 1500)); h.write { updateSettings { it.copy(answerCards = true) } }; until { h.graph.answerCards.value }
        compose.runOnUiThread { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        compose.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has(words) }; still()
        tap(); assertTrue(hasTag("cardUndo")); onMain { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.STARTED }; nothingWent()
    }
    @Test fun theSwitchTurnedOffMeanwhileTakesItBack() {
        open(); tap(); h.write { updateSettings { it.copy(answerCards = false) } }
        until { !hasTag("answerCard") }; nothingWent(); assertTrue("as text again", has("fact: Used | 94% of 200 GB"))
    }

    // ---- what comes in between ----

    private fun other(text: String = "from another screen") = onMain { h.graph.runs.send(h.graph.agents.value.single(), sid, text, ModelChoice(null, null, null)) }

    @Test fun aTaskThatStartsMeanwhileStopsIt() {
        open(); tap(); other(); until { has("Nothing was sent: the chat has moved on.") }; assertFalse(live); assertFalse(hasTag("cardUndo"))
        until { local.runs.isNotEmpty() }; passes(3000); assertEquals("neither beside it nor after it", listOf("from another screen"), inputs())
        local.runs.values.single().finish(output = "Done."); passes(2500); assertEquals("nor once it is over", listOf("from another screen"), inputs())
    }

    /** The race: the 5 s are over, and another task gets through the door first. Held open here, so it is no luck. */
    @Test fun aTaskThatGetsInFirstAtTheLastMomentLeavesItUnsent() {
        open(); assertTrue(h.graph.starting.tryLock()); tap()
        until { model.placing }; assertEquals(emptyList<String>(), inputs())
        assertFalse("on its way: not a second time", live); onMain { model.sendCard(reply, first) { true } }; assertFalse(hasTag("cardUndo"))
        other(); until { local.runs.isNotEmpty() }
        onMain { h.graph.starting.unlock() }
        until { has("Nothing was sent: the chat has moved on.") }; passes(1500)
        assertEquals("not beside it", listOf("from another screen"), inputs()); assertEquals("not behind it", null, h.graph.runs.trackers.value.single().state.value.queued)
        local.runs.values.single().finish(output = "Done."); passes(2500); assertEquals(listOf("from another screen"), inputs()); assertFalse(model.placing)
    }
    /** The same, and that task is over again before it was this one's turn: the reply under it is another. */
    @Test fun norOnceThatTaskIsOver() {
        open(); assertTrue(h.graph.starting.tryLock()); tap(); until { model.placing }
        other(); until { local.runs.isNotEmpty() }; local.runs.values.single().finish(output = "Done."); until { has("Done.") }; passes(500)
        onMain { h.graph.starting.unlock() }; until { has("Nothing was sent: the chat has moved on.") }; passes(1500)
        assertEquals(listOf("from another screen"), inputs())
    }

    @Test fun aReplyWithOtherWordsMeanwhileStopsIt() {
        open(); tap()
        with(local) { sessions[sid]!!.let { it.addMessage(msg("user", "From my computer")); it.addMessage(msg("assistant", "$words\n\n" + block(first, "Something else"))) } }
        onMain { model.refreshLatest() }; until { has("Nothing was sent: the chat has moved on.") }
        nothingWent(); assertTrue("the new one's buttons", live)
    }

    // ---- when there is a button at all ----

    @Test fun onlyTheNewestReplyHasButtons() {
        open("$words\n\n" + block("Go on")); assertTrue(live)
        with(local) { sessions[sid]!!.let { it.addMessage(msg("user", "Go on")); it.addMessage(msg("assistant", "Anything else?\n\n" + block("Yes please"))) } }
        onMain { model.refreshLatest() }; until { has("Anything else?") }; still()
        assertEquals("one button, on the new card", 1, tags("cardButton0")); assertTrue(says("Send: Yes please")); assertFalse(says("Send: Go on")); assertEquals("ticked: it is what was said next", 1, tags("cardChosen"))
        with(local) { sessions[sid]!!.addMessage(msg("user", "Leave it")) }; onMain { model.refreshLatest() }; until { has("Leave it") }; still()
        assertFalse(live); assertEquals("other words: no tick", 1, tags("cardOption")); assertEquals(1, tags("cardChosen"))
    }

    /** One after the other, each alone: whatever waits in the chat, its buttons are words. */
    @Test fun nothingElseMayWait() {
        open(); assertTrue(live)
        fun off(why: String, set: () -> Unit, back: () -> Unit) { onMain(set); compose.waitForIdle(); assertFalse(why, live); onMain { model.sendCard(reply, first) { true } }; assertFalse("$why, tapped", hasTag("cardUndo")); onMain(back); compose.waitForIdle(); assertTrue("after: $why", live) }
        off("words that didn't reach the task", { model.undelivered = "And the logs" }, { model.undelivered = null })
        off("words kept back", { model.heldBack = "And the logs" }, { model.heldBack = null })
        off("words that may have been added", { h.graph.drafts.update(chatKey("agent-0", sid)) { it.copy(additions = listOf(app.talaria.data.Addition("a1", "And the logs", "gone", "Why is it full?", 1))) } }, { h.graph.drafts.update(chatKey("agent-0", sid)) { it.copy(additions = emptyList()) } })
        nothingWent()
    }

    /** The agent never wrote it down, so it knows of no offer: the phone's copy is there to read. */
    @Test fun aReplyOnlyThePhoneHasHasNoLiveButtons() {
        open("Hello. $words", timing = app.talaria.run.Timing(undoMs = 1500, answerGapsMs = listOf(100, 200, 400, 600), endedGapsMs = listOf(100))); local.finalRowDelayMs = -1; type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); r.delta(reply); until { hasTag("answerCard") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        r.finish(output = reply); until { h.graph.runs.trackers.value.isEmpty() }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("answerCard") }; still()
        onMain { assertTrue("the phone's copy", model.kept.isNotEmpty() && model.shownTurns(emptyList()).last().answer == reply) }
        assertFalse(live); assertTrue(hasTag("cardRest0")); onMain { model.sendCard(reply, first) { true } }; assertFalse(hasTag("cardUndo")); passes(2500); assertEquals(listOf("check it"), inputs())
    }

    /** A finished task with a card that isn't in the history yet, while the next one's words come in: read once, not at each word. */
    @Test fun aFinishedTasksCardIsNotReadAtEveryWordOfTheNext() {
        open("Hello. $words", timing = app.talaria.run.Timing(undoMs = 1500, answerGapsMs = listOf(60_000), endedGapsMs = listOf(100))); local.finalRowDelayMs = -1
        type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; local.runs.values.single().finish(output = reply); until { hasTag("answerCard") }; still()
        type("next"); compose.onNodeWithTag("send").performClick(); until { local.runs.size == 2 }; val r = local.runs.values.first { it.input == "next" }; r.delta("Word"); until { has("Word") }; still()
        assertEquals("both are shown as tasks", 2, h.graph.runs.trackers.value.size); assertTrue(hasTag("answerCard"))
        val n = java.util.concurrent.atomic.AtomicInteger(); app.talaria.history.Transcript.onTurns = { rows -> if (rows.any { it.text == first }) n.incrementAndGet() } // its button is looked at as a message would be
        try { repeat(20) { r.delta(" w$it"); until { has(" w$it") }; passes(50) } } finally { app.talaria.history.Transcript.onTurns = null }
        assertEquals(0, n.get())
    }

    /** Whether the agent has it means reading the whole history again: only for a card, and once for the same reply, however often the chat is drawn. */
    @Test fun withAKeptReplyTheHistoryIsNotReadAtEveryDrawing() {
        open("Hello. $words", timing = app.talaria.run.Timing(undoMs = 1500, answerGapsMs = listOf(100, 200, 400, 600), endedGapsMs = listOf(100))); local.finalRowDelayMs = -1; type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); r.delta(reply); until { hasTag("answerCard") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        r.finish(output = reply); until { h.graph.runs.trackers.value.isEmpty() }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("answerCard") }; still()
        onMain {
            assertTrue(model.kept.isNotEmpty()); val t = model.shownTurns(emptyList()); val plain = t.first { it.answer == "Hello. $words" }
            assertEquals("no card", 0, readings { repeat(5) { assertEquals(null, model.cardOpen(emptyList(), listOf(plain))) } })
            assertEquals("a card", 1, readings { repeat(5) { assertEquals(null, model.cardOpen(emptyList(), t)) } })
        }
    }
    private fun readings(f: () -> Unit): Int {
        val n = java.util.concurrent.atomic.AtomicInteger(); val here = Thread.currentThread(); app.talaria.history.Transcript.onTurns = { rows -> if (Thread.currentThread() === here && rows.any { it.text == "Why is it full?" }) n.incrementAndGet() }
        try { f() } finally { app.talaria.history.Transcript.onTurns = null }; return n.get()
    }

    /** The task joins the history while its button waits: another row, the same reply. The wait goes on, and it is sent once. */
    @Test fun theWaitGoesOnAsItsTaskJoinsTheHistory() {
        open("Hello. $words", timing = app.talaria.run.Timing(undoMs = 5000, answerGapsMs = listOf(400, 800, 1500, 2000), endedGapsMs = listOf(100))); local.finalRowDelayMs = 2500
        type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        local.runs.values.single().finish(output = reply); until { live }; still(); assertTrue("not in the history yet", h.graph.runs.trackers.value.isNotEmpty())
        tap(1); assertTrue(hasTag("cardUndo")); until(8000) { h.graph.runs.trackers.value.isEmpty() }; assertTrue("it still waits", model.cardWait != null)
        until(9000) { local.runs.size == 2 }; passes(1000); assertEquals(setOf("check it", second), inputs().toSet()); assertEquals(2, inputs().size)
    }

    /** Each alone is enough: the turn in the history that isn't a whole reply, or the live one that didn't end well. */
    @Test fun onlyAWholeReplyThatWentWellHasButtons() {
        open()
        onMain {
            val t = model.shownTurns(emptyList()); val last = t.last(); val key = last.key
            fun with(x: app.talaria.history.Turn) = model.cardOpen(emptyList(), t.dropLast(1) + x)
            assertEquals(reply, with(last))
            assertEquals("something came after it", null, with(last.copy(endsWithAnswer = false))); assertEquals("cut off", null, with(last.copy(cut = true)))
            assertEquals("the task went on", null, with(last.copy(goesOn = true))); assertEquals("it failed", null, with(last.copy(notice = "The model gave no answer.")))
            for ((why, m) in listOf("failed" to app.talaria.chat.TurnMeta(error = app.talaria.run.RunError.Unreachable), "stopped" to app.talaria.chat.TurnMeta(stopped = true), "restarted" to app.talaria.chat.TurnMeta(restartedAfter = 2))) {
                model.meta[key] = m; assertEquals(why, null, with(last)); model.meta.remove(key) }
            assertEquals("no chat yet", null, model.cardOpen(emptyList(), emptyList())); assertEquals(reply, with(last))
        }
        type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val task = h.graph.runs.trackers.value.single(); local.runs.values.single().finish(output = reply); until { task.state.value.outcome != null && live }
        val s = task.state.value
        onMain {
            fun with(x: app.talaria.run.RunUi) = model.cardOpen(listOf(task to x), model.shownTurns(emptyList()))
            assertEquals(reply, with(s)); assertEquals("nobody knows how it ended", null, with(s.copy(expired = true))); assertEquals("failed", null, with(s.copy(error = app.talaria.run.RunError.Unreachable)))
            assertEquals("stopped", null, with(s.copy(outcome = app.talaria.run.RunPhase.Cancelled))); assertEquals("still at it", null, with(s.copy(outcome = null))); assertEquals("it asks", null, with(s.copy(prompts = listOf(app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p1", 1, command = "ls")))))
            model.liveKept[s.localId] = true; assertEquals("not in the chat", null, with(s)); model.liveKept.remove(s.localId)
        }
    }

    /** What is drawn can be behind: a task that began since, here or on another screen, is asked for by itself. */
    @Test fun aTaskNotDrawnYetCountsToo() {
        open(); onMain {
            val before = model.shownTurns(emptyList()); assertEquals(reply, model.cardOpen(emptyList(), before))
            h.graph.runs.send(h.graph.agents.value.single(), sid, "from another screen", ModelChoice(null, null, null)); assertEquals(null, model.cardOpen(emptyList(), before))
        }
    }

    @Test fun whileATaskRunsAndAsksThereIsNoButton() {
        open(); type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); assertFalse(live)
        r.delta(reply); until { tags("answerCard") == 2 }; still(); assertFalse("the card is there, not its buttons", live)
        r.approval("p1", "docker image prune -a"); until { has("wants to run this") }; still(); assertFalse(live); onMain { model.sendCard(reply, first) { true } }; assertFalse(hasTag("cardUndo"))
        r.settle("p1"); r.finish(output = reply); until { live }; still()
        tap(1); until { local.runs.size == 2 }; assertEquals(setOf("check it", second), inputs().toSet()) // (they have no order)
    }

    @Test fun aReplyThatFailedOrWasStoppedHasNone() {
        open("Hello. $words"); type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); r.delta(reply); until { hasTag("answerCard") }; r.finish(status = "cancelled", output = reply); passes(2500); assertFalse(live)
    }

    @Test fun aSavedCopyOfTheChatHasNone() {
        open(); local.refuseAll = 503; onMain { model.refreshLatest() }; until { model.showingSaved }; compose.waitForIdle(); assertFalse(live)
        local.refuseAll = null; onMain { model.refreshLatest() }; until { live }
    }

    /** A message that failed to go after the tap is one like any other; the card is old. */
    @Test fun aSendThatFailsIsAnOrdinaryOne() { open(); local.refuseAll = 401; tap(); until { has("Not sent") }; still(); assertFalse(live); assertEquals(1, tags("cardChosen")) }

    // ---- a tap that was meant ----

    @Test fun aTapOnACardThatJustMovedDoesNothing() {
        open("Hello. $words"); type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); r.delta(reply); until { hasTag("answerCard") }; r.finish(output = reply)
        // From here on the phone's clock stands still: the card is as new as can be.
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(); live }; steadyNow()
        tap(); assertFalse("too early", hasTag("cardUndo"))
        compose.onNodeWithTag("cardButton0").performTouchInput { down(center) }; still(); if (live) compose.onNodeWithTag("cardButton0").performTouchInput { up() }; compose.waitForIdle()
        assertFalse("nor the finger that was down already", hasTag("cardUndo"))
        still(); tap(); assertTrue("standing still, it does", hasTag("cardUndo"))
    }
    private fun steadyNow() { compose.waitForIdle() }

    /** In the chat itself: the message box grows by a line at a time, as the keyboard would, until another button stands where the finger aimed. */
    @Test fun aButtonTheBoxMovesTakesNoTapMeantForAnother() {
        open(undoMs = 5000); type("one"); still(); val at = node("cardButton0").boundsInRoot.center; val list = node("conversation").boundsInRoot
        var n = 0; while (!node("cardButton1").boundsInRoot.contains(at) && n++ < 8) type("\nmore"); assertTrue("another one is there", node("cardButton1").boundsInRoot.contains(at))
        fun press() { compose.onNodeWithTag("conversation").performTouchInput { down(at - list.topLeft); advanceEventTime(40); up() }; compose.waitForIdle() }
        press(); assertEquals("it was meant for the other one", null, model.cardWait); still(); press(); assertEquals("a moment later it is this one's", second, model.cardWait?.words)
        compose.onNodeWithTag("cardUndo").performClick(); compose.waitForIdle(); nothingWent()
    }

    // ---- while it comes in, and off ----

    /** From its first frame it is as large as it will be; its buttons only wait. */
    @Test fun nothingGrowsWhenTheTaskEnds() {
        open("Hello. $words"); type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); r.delta(reply); until { hasTag("answerCard") }; still()
        fun sizes(row: String) = listOf("answerCard", "${row}0", "${row}1").map { node(it).size to top(it) - top("answerCard") }
        assertEquals("at rest", listOf(0, 1, 1), listOf(tags("cardButton0"), tags("cardRest0"), tags("cardRest1"))); assertFalse("not as an old one", hasTag("cardOption"))
        val before = sizes("cardRest"); compose.onNodeWithTag("cardRest0").performClick(); assertFalse(hasTag("cardUndo"))
        r.finish(output = reply); until { live }; still(); assertEquals(before, sizes("cardButton"))
    }

    @Test fun halfABlockIsNotShownAndTheCardIsTheSameOneAfterwards() {
        open("Hello. $words"); type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); val at = reply.indexOf("```")
        r.delta("Here. " + reply.substring(0, at)); until { has("Here.") }
        for (part in listOf("``", "`talaria-card\n", "title: Disk on ci-1\nfact: Us", "ed | 94% of 200 GB\nbutton: $first\nbutton: $second\n")) { r.delta(part); passes(300); compose.waitForIdle(); assertFalse("after $part", has("```") || has("talaria-card") || has("fact:") || hasTag("answerCard")) }
        r.delta("```"); until { hasTag("answerCard") }; assertTrue(has("94% of 200 GB"))
        r.finish(output = "Here. $reply"); until { live }; still(); assertEquals(1, tags("answerCard")); assertTrue(live)
    }
    @Test fun aBlockThatIsNeverClosedIsText() {
        open("Hello. $words"); type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val r = local.runs.values.single(); val half = reply.removeSuffix("```"); r.delta(half); passes(300); assertFalse(has("fact:")); r.finish(output = half); until { has("fact: Used | 94% of 200 GB") }; assertFalse(hasTag("answerCard"))
    }
    @Test fun aBrokenBlockIsText() { open("$words\n\n" + block(first).replace("title:", "chart:")); assertTrue(has("chart: Disk on ci-1")); assertFalse(hasTag("answerCard")); assertFalse(live) }

    @Test fun offNothingIsDifferent() {
        open(on = false); assertTrue("the block is text", has("fact: Used | 94% of 200 GB")); assertFalse(hasTag("answerCard"))
        onMain { assertEquals(null, model.cardOpen(emptyList(), model.shownTurns(emptyList()))); model.sendCard(reply, first) { true } }; assertFalse(hasTag("cardUndo"))
        type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; passes(300)
        assertEquals("byte for byte", FormattingNote.TEXT, (local.requests("POST", "/v1/runs").first().json()["instructions"] as JsonPrimitive).content)
    }
    @Test fun onAgentsAreToldOfIt() {
        open(); type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        assertEquals(FormattingNote.text(true), (local.requests("POST", "/v1/runs").first().json()["instructions"] as JsonPrimitive).content)
    }

    // ---- elsewhere ----

    @Test fun copyAndTheRestHaveItAsWords() {
        open(); compose.onNodeWithTag("copyAnswer").performClick(); compose.waitForIdle()
        val clip = (h.context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
        until { clip.primaryClip != null }; assertEquals("$words\n\nDisk on ci-1\nUsed: 94% of 200 GB", clip.primaryClip!!.getItemAt(0).text.toString())
    }

    /** A finished task's notice, with the app away. */
    @Test fun theNoticeHasItAsWords() {
        open("Hello. $words"); h.graph.keepAlive.value = true // the foreground service keeps the stream attached
        h.graph.runs.onSettled = { t -> h.graph.javaClass.getDeclaredMethod("onRunSettled", app.talaria.run.RunTracker::class.java).apply { isAccessible = true }.invoke(h.graph, t) }
        app.talaria.notify.Notifier.channels(h.context); org.robolectric.Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        type("check it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        onMain { h.graph.foreground.value = false }; local.runs.values.single().let { it.delta(reply); it.finish(output = reply) }
        val n = org.robolectric.Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
        fun said() = n.allNotifications.map { it.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty() + it.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT) }.filter { words in it }
        until { said().isNotEmpty() }; val t = said().last(); assertTrue(t, "Used: 94% of 200 GB" in t && "talaria-card" !in t && first !in t)
    }

    @Test fun theSwitchIsInTheSettingsAndStartsOff() {
        h = UiHarness("Local" to local); nav = Navigator(Screen.Settings); compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Answer cards") }; assertTrue(has("Replies")); assertTrue(has("Agents may end a reply with a small card of facts and buttons. A tap on a button sends its words as your message. Still new: some models may not get it right."))
        assertFalse(h.graph.answerCards.value); compose.onNode(hasTestTag("answerCardsSwitch")).performClick(); until { h.graph.answerCards.value }
    }
}
